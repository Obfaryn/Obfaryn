package com.peco2282.obfaryn.cli

import com.peco2282.obfaryn.core.mapping.Mapping
import picocli.CommandLine.Command
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters
import picocli.CommandLine.Spec
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.Callable
import kotlin.io.path.readText

/**
 * The N-artifact generalization of `diagnose`: for one original class/method, line up how each
 * artifact of a release set treated it — applied / rejected (rolled back) / skipped (and why), or
 * absent — so a member that SHOULD be protected identically everywhere, but is not, stands out.
 *
 * The report keys by ORIGINAL identities, so the same original member in several artifacts (a shared
 * source built into more than one jar, or a type duplicated across modules) is directly comparable.
 * A row is DIVERGENT when the artifacts that contain the member do not all give it the same status:
 * applied in one jar but skipped/rejected/absent in another is the per-artifact leak the
 * cross-artifact consistency story cares about ("uniformly protected = intended; protected in only
 * some = investigate"). Consistent rows are shown too, so a deliberate uniform keep is visible.
 *
 * Reads only existing artifacts (no re-run). Like `diagnose` and `consistency-check`, its inputs
 * carry original names, so keep them out of distributed artifacts.
 */
@Command(
  name = "diagnose-set", mixinStandardHelpOptions = true,
  description = ["Compare how transforms treated one class/method across a release set of built artifacts."],
)
internal class DiagnoseSetCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec

  @Option(names = ["--artifact"], required = true, paramLabel = "REPORT=MAPPING",
    description = ["An artifact to compare: its transformation-report JSON and (optionally) its mapping, as REPORT=MAPPING or just REPORT. Give once per artifact.",
      "The mapping lets you query by obfuscated names; without it the TARGET is read as an original name."])
  lateinit var artifacts: List<String>

  @Option(names = ["--json"], description = ["Emit the result as JSON instead of text."])
  var json: Boolean = false

  @Option(names = ["--fail-on-divergence"], description = ["Exit non-zero if any pass treated the target differently across the artifacts that contain it."])
  var failOnDivergence: Boolean = false

  @Parameters(index = "0", paramLabel = "TARGET",
    description = ["Class to explain, dotted or internal, optionally 'Class#method'. Names may be original or obfuscated (needs that artifact's mapping)."])
  lateinit var target: String

  /** One artifact's parsed inputs. */
  private class Artifact(val id: String, val report: Path, val mapping: Mapping?)

  /** The status a pass recorded for the target in one artifact, or null when it emitted no row. */
  private class Cell(val status: String, val reason: String)

  override fun call(): Int {
    val parsed = parseArtifacts()
    val (classQuery, methodQuery) = target.split('#', limit = 2).let { it[0] to it.getOrNull(1) }
    val internal = classQuery.replace('.', '/')

    // (methodIdentity -> (pass -> (artifactId -> Cell))), plus which artifacts contained the member at all.
    val byMethod = sortedMapOf<String, MutableMap<String, MutableMap<String, Cell>>>()
    val presentIn = sortedMapOf<String, MutableSet<String>>() // methodIdentity -> artifact ids that had any row

    for (artifact in parsed) {
      val originalClass = artifact.mapping?.originalClass(internal) ?: internal
      val methodNames: Set<String>? = methodQuery?.let { q ->
        val names = linkedSetOf(q)
        artifact.mapping?.methods?.forEach { if (it.owner == originalClass && it.obfuscatedName == q) names += it.name }
        names
      }
      for (pass in DiagnoseCommand.parseReport(artifact.report.readText())) {
        val passId = pass["id"] as? String ?: continue
        @Suppress("UNCHECKED_CAST")
        val methods = pass["methods"] as? List<Map<String, Any?>> ?: emptyList()
        for (row in methods) {
          val id = row["method"] as? String ?: continue
          val (owner, name) = splitIdentity(id) ?: continue
          if (owner != originalClass || (methodNames != null && name !in methodNames)) continue
          val status = row["status"] as? String ?: continue
          val reason = row["reason"] as? String ?: ""
          byMethod.getOrPut(id) { sortedMapOf() }.getOrPut(passId) { sortedMapOf() }[artifact.id] = Cell(status, reason)
          presentIn.getOrPut(id) { sortedSetOf() }.add(artifact.id)
        }
      }
    }

    val ids = parsed.map { it.id }
    val divergences = collectDivergences(byMethod, presentIn, ids)
    val out = spec.commandLine().out
    if (json) out.println(renderJson(parsed, byMethod, presentIn, divergences, ids))
    else renderText(out, parsed, byMethod, presentIn, divergences, ids)
    out.flush()
    return if (failOnDivergence && divergences.isNotEmpty()) 2 else 0
  }

  private fun reportPathOf(entry: String): Path {
    val split = entry.indexOf('=')
    return if (split < 0) Paths.get(entry) else Paths.get(entry.substring(0, split))
  }

  private fun parseArtifacts(): List<Artifact> {
    // Disambiguate ids: use the report file name, falling back to a parent-qualified name on a clash.
    val nameCounts: Map<String, Int> =
      artifacts.map { reportPathOf(it).fileName.toString() }.groupingBy { it }.eachCount()
    return artifacts.map { entry -> parseOne(entry, nameCounts) }
  }

  private fun parseOne(entry: String, nameCounts: Map<String, Int>): Artifact {
    val split = entry.indexOf('=')
    val reportPath = reportPathOf(entry)
    val mappingPath: Path? = if (split < 0) null else {
      require(split > 0 && split < entry.length - 1) { "Each --artifact must be REPORT=MAPPING or REPORT: '$entry'" }
      Paths.get(entry.substring(split + 1))
    }
    require(Files.isRegularFile(reportPath)) { "Transformation report does not exist: $reportPath" }
    mappingPath?.let { require(Files.isRegularFile(it)) { "Mapping does not exist: $it" } }
    val fileName = reportPath.fileName.toString()
    val id = if ((nameCounts[fileName] ?: 0) > 1)
      (reportPath.parent?.fileName?.let { "$it/$fileName" } ?: fileName) else fileName
    return Artifact(id, reportPath, mappingPath?.let { Mapping.read(it) })
  }

  private fun collectDivergences(
    byMethod: Map<String, Map<String, Map<String, Cell>>>,
    presentIn: Map<String, Set<String>>, ids: List<String>,
  ): List<String> {
    val result = mutableListOf<String>()
    for ((identity, passes) in byMethod) {
      val containing = presentIn[identity] ?: emptySet()
      for ((pass, cells) in passes) {
        // Over the artifacts that contain the member, a pass is consistent only if every one of them
        // gave it the SAME status (an artifact that contains the member but emitted no row for this
        // pass counts as "absent", which diverges from one that applied it).
        val statuses = containing.map { cells[it]?.status ?: "absent" }.toSet()
        if (statuses.size > 1) {
          val perArtifact = ids.filter { it in containing }
            .joinToString(", ") { "$it=${cells[it]?.status ?: "absent"}" }
          result += "$pass on $identity: $perArtifact"
        }
      }
    }
    return result
  }

  private fun renderText(
    out: java.io.PrintWriter, parsed: List<Artifact>,
    byMethod: Map<String, Map<String, Map<String, Cell>>>, presentIn: Map<String, Set<String>>,
    divergences: List<String>, ids: List<String>,
  ) {
    out.println("Target: $target")
    out.println("Artifacts (${parsed.size}): ${ids.joinToString(", ")}")
    if (byMethod.isEmpty()) {
      out.println()
      out.println("No per-method transform records for this target in any artifact's report.")
      out.println("(Either nothing matched the name, or only passes that emit no per-method rows — e.g. renaming — touched it.)")
      return
    }
    val width = maxOf(10, ids.maxOf { it.length })
    for ((identity, passes) in byMethod) {
      val containing = presentIn[identity] ?: emptySet()
      out.println()
      out.println("Method: $identity   (in ${containing.size}/${ids.size} artifacts)")
      out.println("  %-20s %s".format("pass", ids.joinToString("  ") { it.padEnd(width) }))
      for ((pass, cells) in passes) {
        val statuses = containing.map { cells[it]?.status ?: "absent" }.toSet()
        val mark = if (statuses.size > 1) "  [DIVERGENT]" else ""
        val cols = ids.joinToString("  ") { (cells[it]?.status ?: if (it in containing) "absent" else "not-present").padEnd(width) }
        out.println("  %-20s %s%s".format(pass, cols, mark))
      }
    }
    out.println()
    if (divergences.isEmpty()) {
      out.println("No divergences: every pass treated this target the same way across the artifacts that contain it.")
    } else {
      out.println("Divergences (${divergences.size}) — treated differently across the artifacts that contain the member:")
      for (d in divergences) out.println("  - $d")
      out.println()
      out.println("A uniform status across all artifacts is an intended keep; a split is the one to investigate:")
      out.println("use `diagnose` on the diverging artifact to see the lever, then re-run its build and re-verify.")
    }
  }

  private fun renderJson(
    parsed: List<Artifact>, byMethod: Map<String, Map<String, Map<String, Cell>>>,
    presentIn: Map<String, Set<String>>, divergences: List<String>, ids: List<String>,
  ): String {
    fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    val methodsJson = byMethod.entries.joinToString(",", "[", "]") { (identity, passes) ->
      val containing = presentIn[identity] ?: emptySet()
      val passesJson = passes.entries.joinToString(",", "[", "]") { (pass, cells) ->
        val statuses = containing.map { cells[it]?.status ?: "absent" }.toSet()
        val cellsJson = ids.joinToString(",", "[", "]") { id ->
          val status = cells[id]?.status ?: if (id in containing) "absent" else "not-present"
          "{${q("artifact")}:${q(id)},${q("status")}:${q(status)},${q("reason")}:${q(cells[id]?.reason ?: "")}}"
        }
        "{${q("pass")}:${q(pass)},${q("divergent")}:${statuses.size > 1},${q("cells")}:$cellsJson}"
      }
      "{${q("method")}:${q(identity)},${q("inArtifacts")}:${containing.size},${q("passes")}:$passesJson}"
    }
    val divJson = divergences.joinToString(",", "[", "]", transform = ::q)
    return "{${q("target")}:${q(target)},${q("artifacts")}:${ids.joinToString(",", "[", "]", transform = ::q)}," +
      "${q("methods")}:$methodsJson,${q("divergences")}:$divJson}"
  }

  /** owner/name split of a `owner/Internal.name desc` identity; null if it has no '.' separator. */
  private fun splitIdentity(identity: String): Pair<String, String>? {
    val dot = identity.indexOf('.')
    if (dot < 0) return null
    return identity.substring(0, dot) to identity.substring(dot + 1).substringBefore('(')
  }
}
