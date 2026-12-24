package com.peco2282.obfaryn.cli

import com.peco2282.obfaryn.api.transformer.MappingFormat
import com.peco2282.obfaryn.api.transformer.StandardPassIds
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
      if (sources.isEmpty()) {
        // A provenance-less (e.g. older) mapping cannot be matched against the JAR; surface that it
        // is unverified rather than silently trusting it.
        spec.commandLine().err.println(
          "warning: the mapping records no provenance source, so --jar cannot confirm it was produced " +
            "for this JAR; proceeding unverified.")
      } else require(sources.any { it.digest == digest }) {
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

    val rows = hits.map { it.pass to it.row }
    val suggestions = buildSuggestions(originalClass, rows)
    val out = spec.commandLine().out
    if (json) out.println(renderJson(originalClass, mappingModel, rows, suggestions))
    else renderText(out, originalClass, classQuery, methodQuery, mappingModel, rows, suggestions)
    out.flush()
    return 0
  }

  /**
   * A single actionable recommendation for one (pass, status, reason) finding: the provenance of
   * that decision in plain words, and the specific levers that change it. Deduplicated across a
   * class's overloads so the output names each distinct decision once.
   */
  internal data class Suggestion(
    val pass: String, val status: String, val reason: String,
    val provenance: String, val levers: List<String>,
  )

  /** Collapses a reason string to the category that selects advice (dropping any `:identity` tail). */
  private fun reasonCategory(reason: String): String = when {
    reason.startsWith("class-rollback") -> "class-rollback"
    reason.startsWith("budget:input-") -> reason           // input-instructions / input-branches
    reason.startsWith("budget:") -> reason.split(':').take(2).joinToString(":")
    else -> reason                                         // feature-policy:x, annotation:X, etc. kept whole
  }

  /** Anchored, metachar-escaped regex for an internal name, as the CLI's `--exclude-*` options expect. */
  private fun pattern(name: String): String =
    "^" + name.replace(Regex("""[\\.\[\](){}+*?^$|]""")) { "\\" + it.value } + "$"

  private fun featureToken(pass: String): String? = when (pass) {
    StandardPassIds.STRING_ENCRYPTION -> "strings"
    StandardPassIds.NUMBER_OBFUSCATION -> "numbers"
    StandardPassIds.CONTROL_FLOW -> "control-flow"
    StandardPassIds.CALL_INDIRECTION -> "calls"
    StandardPassIds.INTEGER_ARITHMETIC -> "integer-arithmetic"
    StandardPassIds.CONSTANT_FIELDS -> "constant-fields"
    else -> null
  }

  private fun buildSuggestions(originalClass: String, hits: List<Pair<String, Map<String, Any?>>>): List<Suggestion> {
    val classPat = pattern(originalClass)
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<Suggestion>()
    for ((pass, row) in hits) {
      val status = row["status"] as? String ?: continue
      val reason = reasonCategory(row["reason"] as? String ?: "")
      if (!seen.add("$pass|$status|$reason")) continue
      result += suggestionFor(pass, status, reason, classPat, row["method"] as? String)
    }
    return result
  }

  private fun suggestionFor(pass: String, status: String, reason: String, classPat: String, methodId: String?): Suggestion {
    val token = featureToken(pass)
    val standard = pass in StandardPassIds.all
    val excludeClass = "--exclude-class '$classPat' (removes this class from every pass)"
    fun s(provenance: String, vararg levers: String) = Suggestion(pass, status, reason, provenance, levers.toList())

    if (pass == StandardPassIds.VIRTUALIZATION) {
      val methodPat = methodId?.let(::pattern) ?: classPat
      return when (status) {
        "applied" -> s("Virtualized this method — a prime suspect if a fault appeared only after obfuscation.",
          "--exclude-virtualization '$methodPat' (keep this method as plain bytecode)",
          "@NoVirtualize or @HotPath on the method",
          "--virtualization-mode eligible (skip unsupported shapes instead of failing)")
        "rejected" -> s("Selected but rolled back, so it kept its original bytecode — not a cause of a transform-introduced fault.",
          "if you want it virtualized, raise the relevant budget or split the method")
        else -> s("Not virtualized (${reason.ifEmpty { "ineligible or excluded" }}); it keeps its original bytecode.",
          "already excluded — no change needed unless you intended it to be virtualized")
      }
    }
    if (pass == StandardPassIds.PRELINK_RUNTIME) return when (status) {
      "applied" -> s("Prelink linkage was injected for this site.",
        "drop --prelink-calls (and --call-indirection if nothing else needs it)")
      else -> s("Prelink did not apply here (${reason.ifEmpty { "not a prelink site" }}).",
        "no change needed")
    }
    if (!standard) return when (status) {
      "applied" -> s("Transformed by a NON-STANDARD pass (an external recipe or platform provider).",
        "see that recipe's own exclusion options", excludeClass)
      else -> s("A non-standard pass did not apply here (${reason.ifEmpty { "—" }}).", excludeClass)
    }

    // Standard body-feature passes (string/number/control-flow/calls/integer/constant-fields).
    return when (status) {
      "applied" -> {
        val levers = buildList {
          if (token != null) add("--disable-feature $token='$classPat' (spare just this class)")
          if (pass == StandardPassIds.CONTROL_FLOW) add("--control-flow-mode none (disable control flow globally)")
          add(excludeClass)
        }
        s("Transformed this method — a suspect if the fault appeared after obfuscation.", *levers.toTypedArray())
      }
      "rejected" -> s(
        "Rolled back to the ORIGINAL bytecode for this class and pass because of a size/budget limit " +
          "($reason) — so this pass is NOT the source of a transform-introduced fault here.",
        "to let it apply: raise --max-growth-percent / --growth-allowance-instructions, or a per-method " +
          "@PerformanceBudget / protectionRules budget")
      else -> when {
        reason.startsWith("annotation:") -> s("Skipped by $reason; the method keeps its original bytecode.",
          "remove that annotation to let the pass run")
        reason.startsWith("feature-policy:") -> {
          val property = reason.substringAfter(':')
          s("Skipped because the '$property' feature is disabled for it (a config flag, a protectionRules entry, or a @Protection annotation).",
            "enable it: drop the disabling --disable-feature${token?.let { " $it" } ?: ""}=… / rule, or @Protection($property = ENABLED)")
        }
        reason.startsWith("budget:input-") -> s("Skipped: the method exceeds an INPUT budget ($reason) before transformation.",
          "raise the input budget via @PerformanceBudget(maxInputInstructions/maxInputBranches) or a protectionRules budget (growth/output levers do not affect input limits)")
        else -> s("Skipped: ${reason.ifEmpty { "nothing eligible or an unsupported shape" }} — nothing to change here.",
          "no actionable lever for this method")
      }
    }
  }

  private fun renderText(
    out: java.io.PrintWriter, originalClass: String, classQuery: String, methodQuery: String?,
    mapping: Mapping?, hits: List<Pair<String, Map<String, Any?>>>, suggestions: List<Suggestion>,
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
      // The descriptor is everything from the first '(' — a method name never contains one. Using
      // substringAfter(name) instead cut at the FIRST occurrence of the name, which garbles the
      // descriptor when the name also appears earlier (e.g. in the owner/package part of the identity).
      val desc = if ('(' in identity) identity.substring(identity.indexOf('(')) else ""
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
    out.println("Suggested levers (which setting to change, and why):")
    for (s in suggestions.sortedWith(compareBy({ it.pass }, { it.status }))) {
      out.println("  %-20s %-9s %s".format(s.pass, s.status, s.provenance))
      for (lever in s.levers) out.println("      - $lever")
    }
    out.println()
    out.println("After changing a lever, re-run the SAME input and re-verify the output before shipping.")
  }

  private fun renderJson(
    originalClass: String, mapping: Mapping?, hits: List<Pair<String, Map<String, Any?>>>,
    suggestions: List<Suggestion>,
  ): String {
    fun q(s: String) = "\"" + jsonEscape(s) + "\""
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
    val suggestionsJson = suggestions.sortedWith(compareBy({ it.pass }, { it.status })).joinToString(",", "[", "]") { s ->
      val leversJson = s.levers.joinToString(",", "[", "]", transform = ::q)
      listOf("pass" to q(s.pass), "status" to q(s.status), "reason" to q(s.reason),
        "provenance" to q(s.provenance), "levers" to leversJson)
        .joinToString(",", "{", "}") { "${q(it.first)}:${it.second}" }
    }
    return "{${q("class")}:${q(originalClass)},${q("obfuscatedClass")}:${obfClass?.let(::q) ?: "null"}," +
      "${q("records")}:$passesJson,${q("suggestions")}:$suggestionsJson}"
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
