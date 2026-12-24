package com.peco2282.obfaryn.cli

import com.peco2282.obfaryn.api.transformer.MappingFormat
import com.peco2282.obfaryn.api.transformer.MemberKey
import com.peco2282.obfaryn.core.mapping.MappingDigest
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import picocli.CommandLine.Spec
import picocli.CommandLine.Model.CommandSpec
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.Callable
import java.util.jar.JarFile
import kotlin.io.path.readText

/**
 * Audits several already-built artifacts (each an output JAR plus its `.mapping.txt`) against one
 * another, without rebuilding, to catch renames that disagree across a release set: a stale mapping
 * applied to a rebuilt dependency, a diamond dependency built against different versions, a swapped
 * JAR/mapping pair, or a reference that would fail to link at runtime. It is the post-build audit
 * counterpart of the build-time guards in apply-mapping and whole-program assembly, and it reads
 * original names from the mappings, so keep its inputs out of distributed artifacts.
 *
 * Three checks, lightest first:
 *  1. Provenance digest: each mapping's recorded source digests must match the actual JARs in the set.
 *  2. Multi-definition: the same original identity appearing in more than one mapping must map to the
 *     same obfuscated name.
 *  3. Cross-artifact references: a reference into a class another artifact ships must resolve to a
 *     member that artifact actually defines (a static pre-check for `NoSuchMethodError` and friends).
 */
@Command(name = "consistency-check", mixinStandardHelpOptions = true,
  description = ["Audit several built artifacts (output JAR + its mapping) for cross-artifact rename consistency."])
internal class ConsistencyCheckCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec

  @Option(names = ["--artifact"], required = true, arity = "1..*", paramLabel = "JAR=MAPPING",
    description = ["An artifact to audit: its output JAR and its mapping file, as JAR=MAPPING. Repeatable.",
      "A whole-program assembly (one mapping, many JARs) is expressed as several JAR=MAPPING pairs sharing one mapping."])
  lateinit var artifacts: List<String>

  @Option(names = ["--json"], description = ["Emit the result as JSON instead of text."])
  var json: Boolean = false

  /** The kind of a reported disagreement; a MISMATCH fails the audit, an ADVISORY only informs. */
  private enum class Severity { MISMATCH, ADVISORY }

  private data class Finding(val check: Int, val severity: Severity, val summary: String)

  /** A class as actually shipped in some artifact's JAR, with just what reference resolution needs. */
  private class ShippedClass(
    val superName: String?, val interfaces: List<String>,
    val members: Set<Pair<String, String>>, // (name, descriptor) of declared methods and fields
  )

  private class Artifact(
    val id: String, val jar: Path, val mapping: Path,
    val classes: Map<String, ShippedClass>, val references: List<Reference>,
  )

  private data class Reference(val owner: String, val name: String, val desc: String)

  override fun call(): Int {
    val parsed = artifacts.map { entry ->
      val split = entry.indexOf('=')
      require(split > 0 && split < entry.length - 1) { "Each --artifact must be JAR=MAPPING: '$entry'" }
      val jar = Paths.get(entry.substring(0, split))
      val mapping = Paths.get(entry.substring(split + 1))
      require(Files.isRegularFile(jar)) { "Artifact JAR does not exist: $jar" }
      require(Files.isRegularFile(mapping)) { "Artifact mapping does not exist: $mapping" }
      val (classes, references) = readJar(jar)
      Artifact(jar.fileName.toString(), jar, mapping, classes, references)
    }
    require(parsed.map { it.jar.toAbsolutePath().normalize() }.distinct().size == parsed.size) {
      "The same JAR was listed more than once"
    }

    val findings = buildList {
      addAll(checkProvenanceDigests(parsed))
      addAll(checkMultipleDefinitions(parsed))
      addAll(checkCrossArtifactReferences(parsed))
    }

    val out = spec.commandLine().out
    val failed = findings.any { it.severity == Severity.MISMATCH }
    if (json) out.println(renderJson(parsed, findings, failed))
    else renderText(out, parsed, findings, failed)
    out.flush()
    return if (failed) 1 else 0
  }

  /** Check 1: every provenance source digest a mapping records must match a JAR in the audited set. */
  private fun checkProvenanceDigests(artifacts: List<Artifact>): List<Finding> {
    // Group digests by id (= file name) into a SET: several audited JARs can share a file name (they
    // live in different directories), so keeping only the last digest would raise a false stale-mapping
    // MISMATCH for a mapping whose source is one of the others. A source matches if ANY same-named JAR
    // in the set carries its digest.
    val digestsByName = artifacts.groupBy({ it.id }) { MappingDigest.of(it.jar) }
    val findings = mutableListOf<Finding>()
    for (artifact in artifacts) {
      val sources = MappingFormat.parse(artifact.mapping.readText()).sources
      if (sources.isEmpty()) {
        findings += Finding(1, Severity.ADVISORY,
          "${artifact.mapping.fileName}: records no provenance source, so its build cannot be verified")
        continue
      }
      for (source in sources) {
        val actual = digestsByName[source.identifier]
        when {
          actual == null -> findings += Finding(1, Severity.ADVISORY,
            "${artifact.mapping.fileName}: source '${source.identifier}' is not in the audited set, so it cannot be verified")
          source.digest !in actual -> findings += Finding(1, Severity.MISMATCH,
            "${artifact.mapping.fileName}: source '${source.identifier}' records digest ${source.digest} but the JAR(s) in the set are ${actual.joinToString(", ")} (stale mapping or swapped JAR)")
        }
      }
    }
    return findings
  }

  /** Check 2: one original identity present in several mappings must map to one obfuscated name. */
  private fun checkMultipleDefinitions(artifacts: List<Artifact>): List<Finding> {
    val findings = mutableListOf<Finding>()
    val classOwners = linkedMapOf<String, Pair<String, String>>() // original class -> (obfuscated, artifact id)
    val members = linkedMapOf<MemberKey, Pair<String, String>>()   // original member -> (obfuscated, artifact id)
    fun <K> record(key: K, value: String, id: String, kind: String, seen: MutableMap<K, Pair<String, String>>) {
      val existing = seen.put(key, value to id)
      if (existing != null && existing.first != value) {
        findings += Finding(2, Severity.MISMATCH,
          "$kind '$key' maps to '${existing.first}' in ${existing.second} but '$value' in $id (artifacts built against different versions)")
      }
    }
    for (artifact in artifacts) {
      val mapping = MappingFormat.parse(artifact.mapping.readText())
      mapping.classes.forEach { (original, obfuscated) -> record(original, obfuscated, artifact.id, "class", classOwners) }
      mapping.methods.forEach { (key, obfuscated) -> record(key, obfuscated, artifact.id, "method", members) }
      mapping.fields.forEach { (key, obfuscated) -> record(key, obfuscated, artifact.id, "field", members) }
    }
    return findings
  }

  /**
   * Check 3: a reference into a class that ANOTHER artifact in the set ships must resolve to a member
   * that artifact actually defines, walking the superclass/interface chain. Conservative to avoid
   * false positives: if the chain reaches a non-`Object` supertype outside the audited set (a JDK or
   * external library type whose members we cannot see here), the reference gets the benefit of the
   * doubt. `java/lang/Object` is treated as a known empty root, with its own methods excluded, so an
   * in-set class whose only external supertype is `Object` is still checked.
   */
  private fun checkCrossArtifactReferences(artifacts: List<Artifact>): List<Finding> {
    val definingArtifact = linkedMapOf<String, String>()
    val allClasses = linkedMapOf<String, ShippedClass>()
    for (artifact in artifacts) for ((name, shipped) in artifact.classes) {
      definingArtifact.putIfAbsent(name, artifact.id)
      allClasses.putIfAbsent(name, shipped)
    }

    // RESOLVED: found in-set. EXTERNAL: the chain left the set (not counting Object) so we cannot
    // tell. UNRESOLVED: the chain stayed in-set (plus Object) and the member is absent. [ownClasses]
    // is the REFERENCING artifact's own classes, preferred over the global first-wins [allClasses] so
    // a class a duplicate ships is resolved against that artifact's own copy, not another's.
    fun resolve(owner: String, name: String, desc: String, ownClasses: Map<String, ShippedClass>): String {
      // Constructors (and <clinit>) are NOT inherited, so a reference to one resolves only against the
      // exact owner class, never a superclass that happens to declare a same-descriptor constructor.
      val notInherited = name == "<init>" || name == "<clinit>"
      val seen = HashSet<String>()
      val queue = ArrayDeque<String>().apply { add(owner) }
      var reachedExternal = false
      while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        if (!seen.add(current)) continue
        val shipped = ownClasses[current] ?: allClasses[current]
        if (shipped == null) {
          if (current != "java/lang/Object") reachedExternal = true
          continue
        }
        if ((name to desc) in shipped.members) return "RESOLVED"
        if (notInherited) continue // do not walk supertypes for a constructor/static initializer
        shipped.superName?.let { queue.add(it) }
        queue.addAll(shipped.interfaces)
      }
      return if (reachedExternal) "EXTERNAL" else "UNRESOLVED"
    }

    val findings = mutableListOf<Finding>()
    for (artifact in artifacts) for (reference in artifact.references) {
      if (reference.owner.startsWith("[")) continue // array type, not a shipped class
      // The referencing artifact ships its OWN copy of the owner: intra-artifact, consistent by
      // construction. This must be tested on the artifact's own classes, NOT the first-wins global
      // owner, or a class two artifacts both ship would be checked against another artifact's copy.
      if (reference.owner in artifact.classes) continue
      val owner = definingArtifact[reference.owner] ?: continue // external/JDK reference, or undefined
      if ((reference.name to reference.desc) in OBJECT_METHODS) continue // inherited from java/lang/Object
      if (resolve(reference.owner, reference.name, reference.desc, artifact.classes) == "UNRESOLVED") {
        findings += Finding(3, Severity.MISMATCH,
          "${artifact.id} references ${reference.owner}.${reference.name}${reference.desc}, which $owner does not define (a runtime link error)")
      }
    }
    return findings
  }

  private companion object {
    /** `java/lang/Object`'s own members; a reference to one resolves even against an in-set root. */
    val OBJECT_METHODS = setOf(
      "equals" to "(Ljava/lang/Object;)Z", "hashCode" to "()I", "toString" to "()Ljava/lang/String;",
      "getClass" to "()Ljava/lang/Class;", "clone" to "()Ljava/lang/Object;", "notify" to "()V",
      "notifyAll" to "()V", "wait" to "()V", "wait" to "(J)V", "wait" to "(JI)V", "finalize" to "()V",
    )
  }

  /** One ASM pass per JAR, collecting both the shipped classes and the outgoing member references. */
  private fun readJar(jar: Path): Pair<Map<String, ShippedClass>, List<Reference>> {
    val classes = linkedMapOf<String, ShippedClass>()
    val references = mutableListOf<Reference>()
    JarFile(jar.toFile()).use { archive ->
      val entries = archive.entries()
      while (entries.hasMoreElements()) {
        val entry = entries.nextElement()
        if (entry.isDirectory || !entry.name.endsWith(".class")) continue
        val bytes = archive.getInputStream(entry).use { it.readBytes() }
        ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
          private var name = ""
          private var superName: String? = null
          private var interfaces = emptyList<String>()
          private val members = linkedSetOf<Pair<String, String>>()
          override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
            this.name = name; this.superName = superName; this.interfaces = interfaces?.toList() ?: emptyList()
          }
          override fun visitMethod(access: Int, methodName: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor {
            members += methodName to descriptor
            return object : MethodVisitor(Opcodes.ASM9) {
              override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                references += Reference(owner, name, descriptor)
              }
              override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                references += Reference(owner, name, descriptor)
              }
            }
          }
          override fun visitField(access: Int, fieldName: String, descriptor: String, signature: String?, value: Any?) = null.also {
            members += fieldName to descriptor
          }
          override fun visitEnd() { classes[name] = ShippedClass(superName, interfaces, members) }
        }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
      }
    }
    return classes to references
  }

  private fun renderText(out: java.io.PrintWriter, artifacts: List<Artifact>, findings: List<Finding>, failed: Boolean) {
    out.println("Audited ${artifacts.size} artifact(s): " + artifacts.joinToString(", ") { it.id })
    val mismatches = findings.filter { it.severity == Severity.MISMATCH }
    val advisories = findings.filter { it.severity == Severity.ADVISORY }
    if (mismatches.isNotEmpty()) {
      out.println("INCONSISTENT — ${mismatches.size} mismatch(es):")
      mismatches.sortedBy { it.check }.forEach { out.println("  - [check ${it.check}] ${it.summary}") }
    } else {
      out.println("CONSISTENT — no cross-artifact mismatch.")
    }
    if (advisories.isNotEmpty()) {
      out.println("Advisories (not failures):")
      advisories.sortedBy { it.check }.forEach { out.println("  - [check ${it.check}] ${it.summary}") }
    }
  }

  private fun renderJson(artifacts: List<Artifact>, findings: List<Finding>, failed: Boolean): String {
    fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    fun finding(f: Finding) = "{${q("check")}:${f.check},${q("severity")}:${q(f.severity.name.lowercase())},${q("summary")}:${q(f.summary)}}"
    val artifactsJson = artifacts.joinToString(",", "[", "]") { q(it.id) }
    val findingsJson = findings.sortedBy { it.check }.joinToString(",", "[", "]", transform = ::finding)
    return "{${q("consistent")}:${!failed},${q("artifacts")}:$artifactsJson,${q("findings")}:$findingsJson}"
  }
}
