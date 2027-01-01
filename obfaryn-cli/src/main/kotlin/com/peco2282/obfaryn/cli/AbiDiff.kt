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
 * that was renamed, had its JVM descriptor changed, or dropped out of the visible surface shows up as
 * a removal — which is exactly a break for such a consumer. A member that stays in the surface but
 * whose access flags changed incompatibly (public → protected, a static/instance flip, a
 * class/interface flip, or newly `final`/`abstract`) is reported as a breaking access change rather
 * than being missed by the name/descriptor key. Added members are reported separately and are not
 * breaking. The command exits non-zero when any breaking change is found, for CI gating.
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

  /** A visible member of the public surface. `descriptor` is empty for a class row. `access` carries
   * the JVM access flags so a flag-only incompatibility (reduced visibility, static/instance flip,
   * class/interface flip, newly final/abstract) is detected even when name and descriptor are unchanged. */
  private data class Member(val kind: Kind, val owner: String, val name: String, val descriptor: String, val access: Int = 0)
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

    // A member still present under the same key (name + descriptor) but whose access flags changed
    // incompatibly is a break that the key-based remove/add/change sets cannot see on their own.
    data class AccessChange(val member: Member, val reason: String)
    val accessChanges = newSurface.mapNotNull { nw ->
      val old = oldByKey[nw.key()] ?: return@mapNotNull null
      breakingAccessChange(old.access, nw.access, nw.kind)?.let { AccessChange(nw, it) }
    }

    val breaking = pureRemoved.isNotEmpty() || changed.isNotEmpty() || accessChanges.isNotEmpty()

    // Transitive impact: which references in each supplied consumer JAR land on a member the new JAR
    // removed or whose descriptor it changed (matched by the OLD key the consumer was compiled with),
    // or on a class the new JAR dropped entirely. This refines "something broke" into "this call site
    // breaks"; it does not change the exit code, which still gates on the producer surface alone.
    val brokenMemberKeys = (pureRemoved.filter { it.kind != Kind.CLASS } + changed.map { it.from })
      .mapTo(HashSet()) { it.key() }
    val removedClassOwners = pureRemoved.filter { it.kind == Kind.CLASS }.mapTo(HashSet()) { it.owner }
    // A consumer binds an inherited member through the static receiver type, which javac records as
    // the instruction owner — so a call to a member declared in a supertype names a subclass that
    // never declared it. Resolve such a reference up the OLD JAR's hierarchy to the class that
    // actually declared it before deciding whether it broke.
    val oldMemberKeys = oldSurface.filter { it.kind != Kind.CLASS }.mapTo(HashSet()) { it.key() }
    val oldHierarchy = classHierarchy(old)
    consumers.forEach { require(Files.isRegularFile(it)) { "Consumer JAR does not exist: $it" } }
    val consumerReports = consumers.map {
      it to consumerBreaks(it, brokenMemberKeys, removedClassOwners, oldMemberKeys, oldHierarchy)
    }

    val out = spec.commandLine().out
    if (json) {
      fun q(s: String) = "\"" + jsonEscape(s) + "\""
      fun arr(ms: List<Member>) = ms.sortedBy { it.render() }.joinToString(",", "[", "]") {
        "{${q("kind")}:${q(it.kind.name.lowercase())},${q("owner")}:${q(it.owner)},${q("name")}:${q(it.name)},${q("descriptor")}:${q(it.descriptor)}}"
      }
      val changedJson = changed.sortedBy { it.from.render() }.joinToString(",", "[", "]") {
        "{${q("owner")}:${q(it.from.owner)},${q("name")}:${q(it.from.name)},${q("from")}:${q(it.from.descriptor)},${q("to")}:${q(it.to.descriptor)}}"
      }
      val accessJson = accessChanges.sortedBy { it.member.render() }.joinToString(",", "[", "]") {
        "{${q("member")}:${q(it.member.render())},${q("change")}:${q(it.reason)}}"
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
      out.println("{${q("breaking")}:$breaking,${q("removed")}:${arr(pureRemoved)},${q("changed")}:$changedJson,${q("accessChanges")}:$accessJson,${q("added")}:${arr(pureAdded)}$consumersTail}")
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
        if (accessChanges.isNotEmpty()) {
          out.println("Changed access (BREAKING):")
          accessChanges.sortedBy { it.member.render() }.forEach { out.println("  ~ ${it.member.render()}  (${it.reason})") }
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

  /**
   * A reason string if the access flags changed from [old] to [new] in a way that breaks a consumer
   * compiled against the old surface, or null if the change is compatible (e.g. protected → public, a
   * dropped final/abstract). Covers reduced visibility, static/instance flips, class/interface flips
   * (class rows only) and newly final/abstract members.
   */
  private fun breakingAccessChange(old: Int, new: Int, kind: Kind): String? {
    val reasons = mutableListOf<String>()
    if ((old and Opcodes.ACC_PUBLIC) != 0 && (new and Opcodes.ACC_PUBLIC) == 0) reasons += "public -> protected"
    if ((old and Opcodes.ACC_STATIC) != (new and Opcodes.ACC_STATIC))
      reasons += if ((new and Opcodes.ACC_STATIC) != 0) "instance -> static" else "static -> instance"
    if ((old and Opcodes.ACC_FINAL) == 0 && (new and Opcodes.ACC_FINAL) != 0) reasons += "now final"
    if ((old and Opcodes.ACC_ABSTRACT) == 0 && (new and Opcodes.ACC_ABSTRACT) != 0) reasons += "now abstract"
    if (kind == Kind.CLASS && (old and Opcodes.ACC_INTERFACE) != (new and Opcodes.ACC_INTERFACE))
      reasons += if ((new and Opcodes.ACC_INTERFACE) != 0) "class -> interface" else "interface -> class"
    return reasons.ifEmpty { null }?.joinToString(", ")
  }

  /** One consumer reference that the new producer JAR would fail to link. */
  private data class Break(val consumer: String, val site: String, val member: String, val reason: String)

  /**
   * References in [consumer] that land on a producer member in [brokenMemberKeys] (a removed or
   * descriptor-changed method/field, keyed as the consumer was compiled) or on a class in
   * [removedClassOwners]. Reads code (method/field instructions) and the class's own supertypes.
   *
   * An inherited member is referenced through the static receiver type, so the instruction owner may
   * be a subclass that never declared it. [oldMemberKeys] and [oldHierarchy] let the reference resolve
   * up the old JAR's class/interface hierarchy to the declaring class (JVM resolution order:
   * superclass chain, then superinterfaces) before it is checked against [brokenMemberKeys], so a
   * broken inherited member is not missed — and a reference that still resolves to a surviving nearer
   * declaration is not falsely flagged.
   */
  private fun consumerBreaks(
    consumer: Path, brokenMemberKeys: Set<String>, removedClassOwners: Set<String>,
    oldMemberKeys: Set<String>, oldHierarchy: Map<String, Hierarchy>,
  ): List<Break> {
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
                  val declarer = declaringOwner("METHOD", o, n, d, oldMemberKeys, oldHierarchy)
                  if (declarer != null) {
                    if ("METHOD $declarer#$n $d" in brokenMemberKeys)
                      breaks += Break(owner, "$mName$mDesc", "$declarer#$n$d", "removed/changed method")
                  } else if (o in removedClassOwners) breaks += Break(owner, "$mName$mDesc", "$o#$n$d", "class removed")
                }
                override fun visitFieldInsn(opcode: Int, o: String, n: String, d: String) {
                  val declarer = declaringOwner("FIELD", o, n, d, oldMemberKeys, oldHierarchy)
                  if (declarer != null) {
                    if ("FIELD $declarer#$n $d" in brokenMemberKeys)
                      breaks += Break(owner, "$mName$mDesc", "$declarer#$n : $d", "removed/changed field")
                  } else if (o in removedClassOwners) breaks += Break(owner, "$mName$mDesc", "$o#$n : $d", "class removed")
                }
              }
          }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
      }
    }
    return breaks.toList()
  }

  /** Supertypes of a class in a JAR, for resolving inherited references. */
  private data class Hierarchy(val superName: String?, val interfaces: List<String>)

  /**
   * The class that declared ([name], [desc]) as a visible member in the old surface, found by
   * resolving from [owner] in JVM order — the superclass chain first, then superinterfaces
   * breadth-first — or null if no class on that chain declared it (an unrelated reference, or a
   * member outside the producer surface). Returning the nearest declarer means a reference that still
   * resolves to a surviving declaration is not mistaken for a break against a removed farther one.
   */
  private fun declaringOwner(
    prefix: String, owner: String, name: String, desc: String,
    oldMemberKeys: Set<String>, hierarchy: Map<String, Hierarchy>,
  ): String? {
    val seen = HashSet<String>()
    val interfaces = ArrayDeque<String>()
    var current: String? = owner
    while (current != null && seen.add(current)) {
      if ("$prefix $current#$name $desc" in oldMemberKeys) return current
      val node = hierarchy[current]
      node?.interfaces?.forEach(interfaces::addLast)
      current = node?.superName
    }
    while (interfaces.isNotEmpty()) {
      val iface = interfaces.removeFirst()
      if (!seen.add(iface)) continue
      if ("$prefix $iface#$name $desc" in oldMemberKeys) return iface
      hierarchy[iface]?.interfaces?.forEach(interfaces::addLast)
    }
    return null
  }

  /** Reads every class's declared supertypes (superName + interfaces) from [jar]. */
  private fun classHierarchy(jar: Path): Map<String, Hierarchy> {
    val map = HashMap<String, Hierarchy>()
    JarFile(jar.toFile()).use { archive ->
      val entries = archive.entries()
      while (entries.hasMoreElements()) {
        val entry = entries.nextElement()
        if (entry.isDirectory || !entry.name.endsWith(".class")) continue
        archive.getInputStream(entry).use { stream ->
          ClassReader(stream.readBytes()).accept(object : ClassVisitor(Opcodes.ASM9) {
            override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
              map[name] = Hierarchy(superName, interfaces?.toList() ?: emptyList())
            }
          }, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
      }
    }
    return map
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
    private var classAccess = 0
    private var visible = false
    // A local or anonymous class carries an EnclosingMethod attribute, which ASM surfaces through
    // visitOuterClass with a non-null enclosing-method name. Such a class is a compiler-generated
    // implementation detail: its name embeds a lexical ordinal (e.g. Foo$build$1) that shifts when
    // unrelated code is added to the enclosing method, and no consumer can bind to it by name in
    // source. A public anonymous object (Kotlin `object : Iface {}` is ACC_PUBLIC, not synthetic)
    // would otherwise enter the surface and make an ordinal shift look like a removed/added type.
    // visitOuterClass is guaranteed to run before visitField/visitMethod/visitEnd, so the class row
    // (emitted in visitEnd) and its members are all gated on the final value.
    private var enclosedInMethod = false
    override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
      owner = name
      classAccess = access
      visible = isVisible(access)
    }
    override fun visitOuterClass(outerOwner: String?, name: String?, descriptor: String?) {
      if (name != null) enclosedInMethod = true
    }
    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
      if (visible && !enclosedInMethod && isVisible(access)) sink += Member(Kind.METHOD, owner, name, descriptor, access)
      return null
    }
    override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
      if (visible && !enclosedInMethod && isVisible(access)) sink += Member(Kind.FIELD, owner, name, descriptor, access)
      return null
    }
    override fun visitEnd() {
      if (visible && !enclosedInMethod) sink += Member(Kind.CLASS, owner, "", "", classAccess)
    }
    /** Part of the consumer-visible surface: public or protected, and not compiler-synthetic. */
    private fun isVisible(access: Int): Boolean =
      (access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED)) != 0 &&
        (access and Opcodes.ACC_SYNTHETIC) == 0
  }
}
