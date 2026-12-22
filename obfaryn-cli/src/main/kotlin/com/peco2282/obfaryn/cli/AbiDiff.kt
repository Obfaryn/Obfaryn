package com.peco2282.obfaryn.cli

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import picocli.CommandLine.Command
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters
import picocli.CommandLine.Spec
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.jar.JarFile

/**
 * Compares the externally visible (public/protected) surface of two output JARs — a previous build
 * and the current one — and reports members a consumer compiled against the previous JAR would no
 * longer find in the current one.
 *
 * The acceptance scenario is binary compatibility of the *shipped* artifact: code built against the
 * old obfuscated JAR must still resolve its types, methods and fields when the JAR is swapped for the
 * new one, without recompiling. So the comparison is over the raw names/descriptors as they appear in
 * each JAR: a kept public API keeps its name across builds and stays matched, while a public member
 * that was renamed, had its JVM descriptor changed, lost visibility or was dropped shows up as a
 * removal — which is exactly a break for such a consumer. Added members are reported separately and
 * are not breaking. The command exits non-zero when any breaking change is found, for CI gating.
 *
 * Only ACC_PUBLIC/ACC_PROTECTED, non-synthetic types and members are considered; a package-private
 * or synthetic member is not part of the consumer-visible contract. Reads the two JARs only.
 */
@Command(
  name = "abi-diff", mixinStandardHelpOptions = true,
  description = ["Report public API members a consumer built against the previous output JAR would lose in the current one."],
)
internal class AbiDiffCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec

  @Option(names = ["--old"], required = true, paramLabel = "JAR",
    description = ["The previous output JAR (the baseline a consumer was compiled against)."])
  lateinit var old: Path

  @Option(names = ["--json"], description = ["Emit the result as JSON instead of text."])
  var json: Boolean = false

  @Option(names = ["--consumer"], paramLabel = "JAR",
    description = ["A JAR compiled against the old surface; report its references the new JAR would " +
      "break (the transitive impact). Repeatable. Does not change the exit code."])
  var consumers: List<Path> = emptyList()

  @Parameters(index = "0", paramLabel = "NEW-JAR",
    description = ["The current output JAR to check against the baseline."])
  lateinit var current: Path

  /** A visible member of the public surface. `descriptor` is empty for a class row. */
  private data class Member(val kind: Kind, val owner: String, val name: String, val descriptor: String)
  private enum class Kind { CLASS, METHOD, FIELD }

  private fun Member.key(): String = "${kind.name} $owner#$name $descriptor"
  /** Identity ignoring the descriptor — two members sharing it but differing in descriptor are a change. */
  private fun Member.nameKey(): String = "${kind.name} $owner#$name"
  private fun Member.render(): String = when (kind) {
    Kind.CLASS -> "class $owner"
    Kind.METHOD -> "$owner#$name$descriptor"
    Kind.FIELD -> "$owner#$name : $descriptor"
  }

  override fun call(): Int {
    require(Files.isRegularFile(old)) { "Previous JAR does not exist: $old" }
    require(Files.isRegularFile(current)) { "Current JAR does not exist: $current" }

    val oldSurface = publicSurface(old)
    val newSurface = publicSurface(current)
    val oldByKey = oldSurface.associateBy { it.key() }
    val newByKey = newSurface.associateBy { it.key() }

    val removed = oldSurface.filter { it.key() !in newByKey }
    val added = newSurface.filter { it.key() !in oldByKey }

    // A method/field whose name still exists on the same owner but with a different descriptor is a
    // changed signature rather than an unrelated remove+add; surface it as such for a clearer report.
    val newNameKeys = newSurface.groupBy { it.nameKey() }
    val addedKeys = added.mapTo(HashSet()) { it.key() }
    data class Change(val from: Member, val to: Member)
    val changed = removed.filter { it.kind != Kind.CLASS }.mapNotNull { gone ->
      newNameKeys[gone.nameKey()]?.firstOrNull { it.key() in addedKeys }?.let { Change(gone, it) }
    }
    val changedFromKeys = changed.mapTo(HashSet()) { it.from.key() }
    val changedToKeys = changed.mapTo(HashSet()) { it.to.key() }
    val pureRemoved = removed.filter { it.key() !in changedFromKeys }
    val pureAdded = added.filter { it.key() !in changedToKeys }

    val breaking = pureRemoved.isNotEmpty() || changed.isNotEmpty()

    // Transitive impact: which references in each supplied consumer JAR land on a member the new JAR
    // removed or whose descriptor it changed (matched by the OLD key the consumer was compiled with),
    // or on a class the new JAR dropped entirely. This refines "something broke" into "this call site
    // breaks"; it does not change the exit code, which still gates on the producer surface alone.
    val brokenMemberKeys = (pureRemoved.filter { it.kind != Kind.CLASS } + changed.map { it.from })
      .mapTo(HashSet()) { it.key() }
    val removedClassOwners = pureRemoved.filter { it.kind == Kind.CLASS }.mapTo(HashSet()) { it.owner }
    consumers.forEach { require(Files.isRegularFile(it)) { "Consumer JAR does not exist: $it" } }
    val consumerReports = consumers.map { it to consumerBreaks(it, brokenMemberKeys, removedClassOwners) }

    val out = spec.commandLine().out
    if (json) {
      fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
      fun arr(ms: List<Member>) = ms.sortedBy { it.render() }.joinToString(",", "[", "]") {
        "{${q("kind")}:${q(it.kind.name.lowercase())},${q("owner")}:${q(it.owner)},${q("name")}:${q(it.name)},${q("descriptor")}:${q(it.descriptor)}}"
      }
      val changedJson = changed.sortedBy { it.from.render() }.joinToString(",", "[", "]") {
        "{${q("owner")}:${q(it.from.owner)},${q("name")}:${q(it.from.name)},${q("from")}:${q(it.from.descriptor)},${q("to")}:${q(it.to.descriptor)}}"
      }
      val consumersTail = if (consumers.isEmpty()) "" else {
        val cj = consumerReports.joinToString(",", "[", "]") { (jar, bks) ->
          val b = bks.sortedBy { it.consumer + it.member }.joinToString(",", "[", "]") {
            "{${q("consumer")}:${q(it.consumer)},${q("site")}:${q(it.site)},${q("member")}:${q(it.member)},${q("reason")}:${q(it.reason)}}"
          }
          "{${q("jar")}:${q(jar.toString())},${q("breaks")}:$b}"
        }
        ",${q("consumers")}:$cj"
      }
      out.println("{${q("breaking")}:$breaking,${q("removed")}:${arr(pureRemoved)},${q("changed")}:$changedJson,${q("added")}:${arr(pureAdded)}$consumersTail}")
    } else {
      if (!breaking && pureAdded.isEmpty()) {
        out.println("No public API changes: a consumer built against $old can use $current unchanged.")
      } else {
        if (pureRemoved.isNotEmpty()) {
          out.println("Removed from the public surface (BREAKING — a consumer bound to the old JAR loses these):")
          pureRemoved.sortedBy { it.render() }.forEach { out.println("  - ${it.render()}") }
        }
        if (changed.isNotEmpty()) {
          out.println("Changed signature (BREAKING):")
          changed.sortedBy { it.from.render() }.forEach { out.println("  ~ ${it.from.owner}#${it.from.name} : ${it.from.descriptor} -> ${it.to.descriptor}") }
        }
        if (pureAdded.isNotEmpty()) {
          out.println("Added to the public surface (compatible):")
          pureAdded.sortedBy { it.render() }.forEach { out.println("  + ${it.render()}") }
        }
        out.println()
        out.println(if (breaking)
          "Breaking: swapping $current for $old would break consumers compiled against the old JAR. " +
            "Keep these members' names and descriptors (e.g. --keep, or a consistent --apply-mapping) to preserve the contract."
        else "Only additive changes; the swap is binary-compatible.")
      }
      if (consumers.isNotEmpty()) {
        out.println()
        out.println("Consumer impact (transitive):")
        for ((jar, bks) in consumerReports) {
          if (bks.isEmpty()) {
            out.println("  $jar: no references to the removed/changed surface — binary-compatible.")
          } else {
            out.println("  $jar: ${bks.size} breaking reference(s) (BREAKING):")
            bks.sortedBy { it.consumer + it.member }.forEach {
              out.println("    ! ${it.consumer}#${it.site} -> ${it.member}  (${it.reason})")
            }
          }
        }
      }
    }
    out.flush()
    return if (breaking) 1 else 0
  }

  /** One consumer reference that the new producer JAR would fail to link. */
  private data class Break(val consumer: String, val site: String, val member: String, val reason: String)

  /**
   * References in [consumer] that land on a producer member in [brokenMemberKeys] (a removed or
   * descriptor-changed method/field, keyed as the consumer was compiled) or on a class in
   * [removedClassOwners]. Reads code (method/field instructions) and the class's own supertypes.
   */
  private fun consumerBreaks(consumer: Path, brokenMemberKeys: Set<String>, removedClassOwners: Set<String>): List<Break> {
    val breaks = LinkedHashSet<Break>()
    JarFile(consumer.toFile()).use { archive ->
      val entries = archive.entries()
      while (entries.hasMoreElements()) {
        val entry = entries.nextElement()
        if (entry.isDirectory || !entry.name.endsWith(".class")) continue
        archive.getInputStream(entry).use { stream ->
          ClassReader(stream.readBytes()).accept(object : ClassVisitor(Opcodes.ASM9) {
            private var owner = ""
            override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
              owner = name
              if (superName != null && superName in removedClassOwners) breaks += Break(owner, "<class>", "class $superName", "class removed")
              interfaces?.forEach { if (it in removedClassOwners) breaks += Break(owner, "<class>", "class $it", "class removed") }
            }
            override fun visitMethod(access: Int, mName: String, mDesc: String, signature: String?, exceptions: Array<out String>?): MethodVisitor =
              object : MethodVisitor(Opcodes.ASM9) {
                override fun visitMethodInsn(opcode: Int, o: String, n: String, d: String, itf: Boolean) {
                  if ("METHOD $o#$n $d" in brokenMemberKeys) breaks += Break(owner, "$mName$mDesc", "$o#$n$d", "removed/changed method")
                  else if (o in removedClassOwners) breaks += Break(owner, "$mName$mDesc", "$o#$n$d", "class removed")
                }
                override fun visitFieldInsn(opcode: Int, o: String, n: String, d: String) {
                  if ("FIELD $o#$n $d" in brokenMemberKeys) breaks += Break(owner, "$mName$mDesc", "$o#$n : $d", "removed/changed field")
                  else if (o in removedClassOwners) breaks += Break(owner, "$mName$mDesc", "$o#$n : $d", "class removed")
                }
              }
          }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
      }
    }
    return breaks.toList()
  }

  /** Collects the public/protected, non-synthetic classes, methods and fields of [jar]. */
  private fun publicSurface(jar: Path): List<Member> {
    val members = mutableListOf<Member>()
    JarFile(jar.toFile()).use { archive ->
      val entries = archive.entries()
      while (entries.hasMoreElements()) {
        val entry = entries.nextElement()
        if (entry.isDirectory || !entry.name.endsWith(".class")) continue
        archive.getInputStream(entry).use { stream ->
          ClassReader(stream.readBytes()).accept(SurfaceVisitor(members),
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
      }
    }
    return members
  }

  private inner class SurfaceVisitor(private val sink: MutableList<Member>) : ClassVisitor(Opcodes.ASM9) {
    private var owner = ""
    private var visible = false
    override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
      owner = name
      visible = isVisible(access)
      if (visible) sink += Member(Kind.CLASS, name, "", "")
    }
    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
      if (visible && isVisible(access)) sink += Member(Kind.METHOD, owner, name, descriptor)
      return null
    }
    override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
      if (visible && isVisible(access)) sink += Member(Kind.FIELD, owner, name, descriptor)
      return null
    }
    /** Part of the consumer-visible surface: public or protected, and not compiler-synthetic. */
    private fun isVisible(access: Int): Boolean =
      (access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED)) != 0 &&
        (access and Opcodes.ACC_SYNTHETIC) == 0
  }
}
