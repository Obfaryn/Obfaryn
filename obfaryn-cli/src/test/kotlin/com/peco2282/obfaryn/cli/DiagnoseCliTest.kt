package com.peco2282.obfaryn.cli

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.writeText

class DiagnoseCliTest {
  @TempDir lateinit var dir: Path

  private fun run(vararg args: String): Pair<Int, String> {
    val out = StringWriter()
    val status = runCli(arrayOf(*args), PrintWriter(out, true), PrintWriter(StringWriter(), true))
    return status to out.toString()
  }

  private fun obfuscatedBuild(): Triple<Path, Path, Path> {
    val src = dir.resolve("app/A.java")
    Files.createDirectories(src.parent)
    src.writeText(
      "package app;\n" +
        "public class A {\n" +
        "  public int foo(int x) { if (x > 3) { x += 1; } else { x -= 1; } for (int i = 0; i < x; i++) { x += i; } return x; }\n" +
        "}\n")
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "8", "-d", dir.toString(), src.toString()))
    val input = dir.resolve("in.jar")
    JarOutputStream(Files.newOutputStream(input)).use { jar ->
      jar.putNextEntry(JarEntry("app/A.class")); jar.write(Files.readAllBytes(dir.resolve("app/A.class"))); jar.closeEntry()
    }
    val out = dir.resolve("out.jar")
    val report = dir.resolve("report.json")
    val mapping = dir.resolve("map.txt")
    val (status, _) = run(input.toString(), "-o", out.toString(), "--application-package", "app",
      "--control-flow", "--seed", "7", "--transformation-report", report.toString(), "--mapping", mapping.toString())
    assertEquals(0, status)
    return Triple(out, report, mapping)
  }

  @Test fun diagnoseJoinsReportAndMappingForAQueriedMethod() {
    val (out, report, mapping) = obfuscatedBuild()
    val (status, text) = run("diagnose", "--transformation-report", report.toString(),
      "--mapping", mapping.toString(), "--jar", out.toString(), "app.A#foo")
    assertEquals(0, status, text)
    // The queried method's original class and its obfuscated rename are both shown.
    assertTrue(text.contains("app/A"), text)
    assertTrue(Regex("obfuscated: \\S+").containsMatchIn(text), text)
    // Control-flow was applied to foo, so it appears with its outcome; the bisect hint is printed.
    assertTrue(text.contains("control-flow"), text)
    assertTrue(text.contains("applied"), text)
    assertTrue(text.contains("re-verify"), text)
  }

  @Test fun diagnoseSuggestsSpecificLeversForAnAppliedPass() {
    val (out, report, mapping) = obfuscatedBuild()
    val (status, text) = run("diagnose", "--transformation-report", report.toString(),
      "--mapping", mapping.toString(), "--jar", out.toString(), "app.A#foo")
    assertEquals(0, status, text)
    // Step 2: the generic hint is replaced by per-finding provenance and a concrete lever naming
    // the pass's own exclusion option, scoped to the queried class as an anchored regex.
    assertTrue(text.contains("Suggested levers"), text)
    assertTrue(text.contains("--disable-feature control-flow='^app/A$'"), text)
    assertTrue(text.contains("--control-flow-mode none"), text)
    assertTrue(text.contains("re-verify"), text)
  }

  @Test fun diagnoseEmitsLeverSuggestionsInJson() {
    val (out, report, mapping) = obfuscatedBuild()
    val (status, text) = run("diagnose", "--transformation-report", report.toString(),
      "--mapping", mapping.toString(), "--jar", out.toString(), "--json", "app.A#foo")
    assertEquals(0, status, text)
    assertTrue(text.contains("\"suggestions\":["), text)
    assertTrue(text.contains("\"pass\":\"control-flow\""), text)
    assertTrue(text.contains("\"levers\":["), text)
    assertTrue(text.contains("--disable-feature control-flow="), text)
  }

  @Test fun diagnoseAcceptsAnObfuscatedMethodNameAndEmitsJson() {
    val (_, report, mapping) = obfuscatedBuild()
    // Recover foo's obfuscated name from the mapping, then query by it.
    val obfName = Regex("""\bfoo\s*\(I\)I\s*->\s*(\S+)""").find(mapping.toFile().readText())?.groupValues?.get(1)
      ?: Regex("""(?m)^\s*foo.*->\s*(\S+)""").find(mapping.toFile().readText())?.groupValues?.get(1)
    assertNotNull(obfName, "could not find foo's obfuscated name in the mapping")
    val (status, text) = run("diagnose", "--transformation-report", report.toString(),
      "--mapping", mapping.toString(), "--json", "app/A#$obfName")
    assertEquals(0, status, text)
    assertTrue(text.trimStart().startsWith("{"), text)
    assertTrue(text.contains("\"class\":\"app/A\""), text)
    assertTrue(text.contains("\"pass\":\"control-flow\""), text)
  }

  @Test fun diagnoseRejectsAMappingFromADifferentBuild() {
    val (out, report, mapping) = obfuscatedBuild()
    // A second, independent build produces a different output JAR; its digest will not match the
    // first build's mapping provenance, so diagnosing them together must fail.
    val other = dir.resolve("other.jar")
    val (s, _) = run(dir.resolve("in.jar").toString(), "-o", other.toString(), "--application-package", "app",
      "--control-flow", "--seed", "99", "--transformation-report", dir.resolve("r2.json").toString(),
      "--mapping", dir.resolve("m2.txt").toString())
    assertEquals(0, s)
    val (status, _) = run("diagnose", "--transformation-report", report.toString(),
      "--mapping", mapping.toString(), "--jar", other.toString(), "app.A#foo")
    assertNotEquals(0, status, "diagnosing a mapping against a different build's jar must fail")
  }

  @Test fun diagnoseWarnsButProceedsWhenMappingHasNoProvenanceSource(@TempDir ignored: Path) {
    val (out, report, mapping) = obfuscatedBuild()
    // A provenance-less mapping (e.g. an older build): strip its "# source" lines.
    val noSource = dir.resolve("no-source.map.txt")
    noSource.writeText(Files.readAllLines(mapping).filterNot { it.startsWith("# source ") }.joinToString("\n", postfix = "\n"))
    val outText = StringWriter()
    val errText = StringWriter()
    val status = runCli(arrayOf("diagnose", "--transformation-report", report.toString(),
      "--mapping", noSource.toString(), "--jar", out.toString(), "app.A#foo"),
      PrintWriter(outText, true), PrintWriter(errText, true))
    assertEquals(0, status, errText.toString())
    assertTrue(errText.toString().contains("no provenance source") && errText.toString().contains("unverified")) {
      "an unverifiable mapping must be surfaced as a warning: ${errText}"
    }
  }

  @Test fun versionReadsTheBuildVersionNotAHardcodedLiteral() {
    val (status, text) = run("--version")
    assertEquals(0, status)
    assertTrue(text.contains("obfaryn"), text)
    assertFalse(text.contains("1.0.0"), "version must not be the old hard-coded 1.0.0")
  }
}
