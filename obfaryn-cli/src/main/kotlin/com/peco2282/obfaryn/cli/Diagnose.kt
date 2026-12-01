package com.peco2282.obfaryn.cli

import com.peco2282.obfaryn.api.transformer.MappingFormat
import com.peco2282.obfaryn.core.mapping.Mapping
import com.peco2282.obfaryn.core.mapping.MappingDigest
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters
import picocli.CommandLine.Spec
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import kotlin.io.path.readText

/**
 * Joins a build's mapping and transformation report to explain, for one original (or obfuscated)
 * class/method, which reporting passes touched it, how (applied / rejected-rolled-back / skipped)
 * and why (the recorded reason, e.g. a budget rollback or an exclusion). It turns a name recovered
 * from a crash in a shipped JAR into "which setting to narrow and re-verify" instead of broadly
 * disabling protections to bisect.
 *
 * Reads only existing artifacts (no re-run). Passes that do not emit per-method rows (e.g. renaming)
 * are not listed here; the rename result for the queried member is shown from the mapping.
 */
@Command(
  name = "diagnose", mixinStandardHelpOptions = true,
  description = ["Explain which transforms touched a class/method, and why, from a build's mapping and transformation report."],
)
internal class DiagnoseCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec

  @Option(names = ["--transformation-report"], required = true, paramLabel = "FILE",
    description = ["The build's per-method transformation report JSON (obfuscate --transformation-report)."])
  lateinit var report: Path

  @Option(names = ["--mapping"], paramLabel = "FILE",
    description = ["The build's rename mapping. Lets you query by obfuscated names and shows the member's renamed form."])
  var mapping: Path? = null

  @Option(names = ["--jar"], paramLabel = "FILE",
    description = ["The obfuscated output JAR. Verified against the mapping's provenance so a mismatched build is caught."])
  var jar: Path? = null

  @Option(names = ["--json"], description = ["Emit the result as JSON instead of text."])
  var json: Boolean = false

  @Parameters(index = "0", paramLabel = "TARGET",
    description = ["Class to explain, dotted or internal, optionally 'Class#method'. Names may be original or obfuscated."])
  lateinit var target: String

  override fun call(): Int {
    require(Files.isRegularFile(report)) { "Transformation report does not exist: $report" }
    val mappingModel = mapping?.also { require(Files.isRegularFile(it)) { "Mapping does not exist: $it" } }?.let { Mapping.read(it) }
    val mappingText = mapping?.readText()

    // Guard: diagnosing the report/mapping of a DIFFERENT build than the jar is a silent foot-gun;
    // the mapping records the output's digest as a provenance source, so verify it matches.
    jar?.let { artifact ->
      require(Files.isRegularFile(artifact)) { "JAR does not exist: $artifact" }
      val sources = mappingText?.let { MappingFormat.parse(it).sources }.orEmpty()
      require(mappingText != null) { "--jar needs --mapping to check provenance" }
      val digest = MappingDigest.of(artifact)
      require(sources.isEmpty() || sources.any { it.digest == digest }) {
        "The mapping was not produced for this JAR (no provenance source matches its digest); " +
          "diagnosing a different build would mislead. Use the mapping and report from the same build."
      }
    }

    val (classQuery, methodQuery) = target.split('#', limit = 2).let { it[0] to it.getOrNull(1) }
    val internal = classQuery.replace('.', '/')
    // originalClass returns the input unchanged when it is not an obfuscated name, so this accepts an
    // original name as-is and maps an obfuscated one back -- the report keys by original identities.
    val originalClass = mappingModel?.originalClass(internal) ?: internal

    // Candidate original method names: the query itself (treated as original) plus, if it was an
    // obfuscated name, the original(s) it maps to for this class.
    val methodNames: Set<String>? = methodQuery?.let { q ->
      val names = linkedSetOf(q)
      mappingModel?.let { m ->
        m.methodsOf(originalClass).forEach { if (it.obfuscatedName == q) names += it.name }
      }
      names
    }

    val passes = parseReport(report.readText())
    // (passId, row) for every method row under this class that matches the method filter.
    data class Hit(val pass: String, val row: Map<String, Any?>)
    val hits = passes.flatMap { pass ->
      val passId = pass["id"] as? String ?: return@flatMap emptyList<Hit>()
      @Suppress("UNCHECKED_CAST")
      val methods = pass["methods"] as? List<Map<String, Any?>> ?: emptyList()
      methods.filter { row ->
        val id = row["method"] as? String ?: return@filter false
        val (owner, name) = splitIdentity(id) ?: return@filter false
        owner == originalClass && (methodNames == null || name in methodNames)
      }.map { Hit(passId, it) }
    }

    val out = spec.commandLine().out
    if (json) out.println(renderJson(originalClass, mappingModel, hits.map { it.pass to it.row }))
    else renderText(out, originalClass, classQuery, methodQuery, mappingModel, hits.map { it.pass to it.row })
    out.flush()
    return 0
  }

  private fun renderText(
    out: java.io.PrintWriter, originalClass: String, classQuery: String, methodQuery: String?,
    mapping: Mapping?, hits: List<Pair<String, Map<String, Any?>>>,
  ) {
    val obfClass = mapping?.obfuscatedClassOf(originalClass)
    out.println("Class (original): $originalClass" + (obfClass?.let { "   (obfuscated: $it)" } ?: ""))
    if (methodQuery != null) out.println("Method query: $methodQuery")
    if (hits.isEmpty()) {
      out.println()
      out.println("No per-method transform records for this target in the report.")
      out.println("(Either nothing matched the name, or only passes that emit no per-method rows — e.g. renaming — touched it.)")
      if (mapping?.originalClass(classQuery.replace('.', '/')) == classQuery.replace('.', '/') && obfClass == null)
        out.println("Note: '$classQuery' was not found in the mapping as an original or obfuscated class name.")
      return
    }
    // Group by the method identity so overloads are listed separately.
    val byMethod = hits.groupBy { (it.second["method"] as String) }
    for ((identity, rows) in byMethod.toSortedMap()) {
      val (_, name) = splitIdentity(identity)!!
      val desc = identity.substringAfter(name).ifEmpty { "" }
      val obfName = mapping?.methodsOf(originalClass)?.firstOrNull { it.name == name && (identity.endsWith(it.descriptor)) }?.obfuscatedName
      out.println()
      out.println("Method: $name$desc" + (obfName?.let { "   (obfuscated: $it)" } ?: ""))
      for ((pass, row) in rows.sortedBy { it.first }) {
        val status = row["status"] as? String ?: "?"
        val reason = row["reason"] as? String ?: ""
        val inI = (row["inputInstructions"] as? Number)?.toInt() ?: 0
        val outI = (row["outputInstructions"] as? Number)?.toInt() ?: 0
        val inB = (row["inputCodeBytes"] as? Number)?.toInt() ?: 0
        val outB = (row["outputCodeBytes"] as? Number)?.toInt() ?: 0
        val sizes = if (status == "applied" || status == "rejected") "  (insns $inI->$outI, bytes $inB->$outB)" else ""
        out.println("  %-20s %-9s %s%s".format(pass, status, reason, sizes))
        (row["appliedConstraints"] as? Map<*, *>)?.let { budget ->
          out.println("      budget in effect: " + budget.entries.joinToString(", ") { "${it.key}=${(it.value as? Number)?.toInt() ?: it.value}" })
        }
      }
    }
    out.println()
    out.println("To bisect: re-run with the suspected pass narrowed to this class/scope (e.g. its " +
      "exclude option, or controlFlowMode=NONE for a control-flow break) and re-verify the same input.")
  }

  private fun renderJson(
    originalClass: String, mapping: Mapping?, hits: List<Pair<String, Map<String, Any?>>>,
  ): String {
    fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    val obfClass = mapping?.obfuscatedClassOf(originalClass)
    val passesJson = hits.joinToString(",", "[", "]") { (pass, row) ->
      val fields = listOf(
        "pass" to q(pass),
        "method" to q(row["method"] as? String ?: ""),
        "status" to q(row["status"] as? String ?: ""),
        "reason" to q(row["reason"] as? String ?: ""),
        "inputInstructions" to ((row["inputInstructions"] as? Number)?.toInt() ?: 0).toString(),
        "outputInstructions" to ((row["outputInstructions"] as? Number)?.toInt() ?: 0).toString(),
        "inputCodeBytes" to ((row["inputCodeBytes"] as? Number)?.toInt() ?: 0).toString(),
        "outputCodeBytes" to ((row["outputCodeBytes"] as? Number)?.toInt() ?: 0).toString(),
      )
      fields.joinToString(",", "{", "}") { "${q(it.first)}:${it.second}" }
    }
    return "{${q("class")}:${q(originalClass)},${q("obfuscatedClass")}:${obfClass?.let(::q) ?: "null"},${q("records")}:$passesJson}"
  }

  /** owner/name split of a `owner/Internal.name desc` identity; null if it has no '.' separator. */
  private fun splitIdentity(identity: String): Pair<String, String>? {
    val dot = identity.indexOf('.')
    if (dot < 0) return null
    val owner = identity.substring(0, dot)
    val name = identity.substring(dot + 1).substringBefore('(')
    return owner to name
  }

  companion object {
    /** Minimal JSON reader for the known transformation-report schema; returns the `passes` list. */
    @Suppress("UNCHECKED_CAST")
    internal fun parseReport(text: String): List<Map<String, Any?>> {
      val root = Json(text).parse() as? Map<String, Any?> ?: return emptyList()
      return root["passes"] as? List<Map<String, Any?>> ?: emptyList()
    }
  }
}

/** Convenience lookups the reverse-only [Mapping] does not expose directly. */
private fun Mapping.obfuscatedClassOf(original: String): String? = classes[original]
private fun Mapping.methodsOf(originalClass: String) = methods.filter { it.owner == originalClass }

/** A tiny, dependency-free recursive-descent JSON parser (objects, arrays, strings, numbers, keywords). */
private class Json(private val s: String) {
  private var i = 0
  fun parse(): Any? { val v = value(); ws(); return v }
  private fun value(): Any? {
    ws()
    return when (val c = s[i]) {
      '{' -> obj(); '[' -> arr(); '"' -> str()
      't' -> { expect("true"); true }; 'f' -> { expect("false"); false }; 'n' -> { expect("null"); null }
      else -> if (c == '-' || c in '0'..'9') num() else error("Unexpected '$c' at $i")
    }
  }
  private fun obj(): Map<String, Any?> {
    val m = LinkedHashMap<String, Any?>(); i++; ws()
    if (s[i] == '}') { i++; return m }
    while (true) {
      ws(); val k = str(); ws(); require(s[i] == ':') { "Expected ':' at $i" }; i++
      m[k] = value(); ws()
      when (s[i]) { ',' -> { i++; }; '}' -> { i++; return m }; else -> error("Expected ',' or '}' at $i") }
    }
  }
  private fun arr(): List<Any?> {
    val a = ArrayList<Any?>(); i++; ws()
    if (s[i] == ']') { i++; return a }
    while (true) {
      a += value(); ws()
      when (s[i]) { ',' -> { i++; }; ']' -> { i++; return a }; else -> error("Expected ',' or ']' at $i") }
    }
  }
  private fun str(): String {
    require(s[i] == '"') { "Expected string at $i" }; i++
    val b = StringBuilder()
    while (s[i] != '"') {
      val c = s[i++]
      if (c == '\\') when (val e = s[i++]) {
        '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/'); 'n' -> b.append('\n')
        't' -> b.append('\t'); 'r' -> b.append('\r'); 'b' -> b.append('\b'); 'f' -> b.append('\u000C')
        'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
        else -> error("Bad escape '\\$e' at ${i - 1}")
      } else b.append(c)
    }
    i++; return b.toString()
  }
  private fun num(): Double {
    val start = i
    while (i < s.length && (s[i] in "0123456789+-.eE")) i++
    return s.substring(start, i).toDouble()
  }
  private fun expect(word: String) { require(s.startsWith(word, i)) { "Expected '$word' at $i" }; i += word.length }
  private fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
}
