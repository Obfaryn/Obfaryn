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

class DiagnoseSetCliTest {
  @TempDir lateinit var dir: Path

  private fun run(vararg args: String): Pair<Int, String> {
    val out = StringWriter()
    val err = StringWriter()
    val status = runCli(arrayOf(*args), PrintWriter(out, true), PrintWriter(err, true))
    // Fold stderr into the returned text so a usage/parse error is visible in an assertion message.
    return status to (out.toString() + err.toString())
  }

  /** Builds one obfuscated artifact of a shared source; `controlFlow` toggles that one pass. */
  private fun build(name: String, controlFlow: Boolean): Pair<Path, Path> {
    val src = dir.resolve("src/app/A.java")
    Files.createDirectories(src.parent)
    src.writeText(
      "package app;\n" +
        "public class A {\n" +
        "  public int foo(int x) { if (x > 3) { x += 1; } else { x -= 1; } for (int i = 0; i < x; i++) { x += i; } return x; }\n" +
        "}\n")
    val classes = dir.resolve("$name-classes")
    Files.createDirectories(classes)
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "8", "-d", classes.toString(), src.toString()))
    val input = dir.resolve("$name-in.jar")
    JarOutputStream(Files.newOutputStream(input)).use { jar ->
      jar.putNextEntry(JarEntry("app/A.class")); jar.write(Files.readAllBytes(classes.resolve("app/A.class"))); jar.closeEntry()
    }
    val report = dir.resolve("$name.json")
    val mapping = dir.resolve("$name-map.txt")
    val args = mutableListOf(input.toString(), "-o", dir.resolve("$name-out.jar").toString(),
      "--application-package", "app", "--seed", "7",
      "--transformation-report", report.toString(), "--mapping", mapping.toString())
    if (controlFlow) args += "--control-flow"
    val (status, text) = run(*args.toTypedArray())
    assertEquals(0, status, text)
    return report to mapping
  }

  @Test fun `diagnose-set flags a pass applied in one artifact but absent in another`() {
    val (r1, m1) = build("one", controlFlow = true)
    val (r2, m2) = build("two", controlFlow = false)
    val (status, text) = run("diagnose-set", "--artifact", "$r1=$m1", "--artifact", "$r2=$m2", "app.A#foo")
    assertEquals(0, status, text)
    assertTrue(text.contains("app/A.foo"), text)
    // control-flow ran only in artifact one, so it diverges across the two.
    assertTrue(text.contains("control-flow") && text.contains("[DIVERGENT]"), text)
    assertTrue(text.contains("Divergences"), text)
    assertTrue(text.contains("one.json") && text.contains("two.json"), text)
  }

  @Test fun `diagnose-set reports no divergence when the configs match`() {
    val (r1, m1) = build("a", controlFlow = true)
    val (r2, m2) = build("b", controlFlow = true)
    val (status, text) = run("diagnose-set", "--artifact", "$r1=$m1", "--artifact", "$r2=$m2", "app.A#foo")
    assertEquals(0, status, text)
    assertTrue(text.contains("No divergences"), text)
    assertFalse(text.contains("[DIVERGENT]"), text)
  }

  @Test fun `fail-on-divergence exits non-zero on a split`() {
    val (r1, m1) = build("x", controlFlow = true)
    val (r2, m2) = build("y", controlFlow = false)
    val (status, _) = run("diagnose-set", "--fail-on-divergence", "--artifact", "$r1=$m1", "--artifact", "$r2=$m2", "app.A#foo")
    assertEquals(2, status)
  }

  @Test fun `diagnose-set works without mappings using original names`() {
    val (r1, _) = build("p", controlFlow = true)
    val (r2, _) = build("q", controlFlow = true)
    val (status, text) = run("diagnose-set", "--artifact", r1.toString(), "--artifact", r2.toString(), "app.A#foo")
    assertEquals(0, status, text)
    assertTrue(text.contains("app/A.foo"), text)
  }

  @Test fun `json output lists the per-artifact cells and divergence flag`() {
    val (r1, m1) = build("j1", controlFlow = true)
    val (r2, m2) = build("j2", controlFlow = false)
    val (status, text) = run("diagnose-set", "--json", "--artifact", "$r1=$m1", "--artifact", "$r2=$m2", "app.A#foo")
    assertEquals(0, status, text)
    assertTrue(text.contains("\"divergences\""), text)
    assertTrue(text.contains("\"divergent\":true"), text)
    assertTrue(text.contains("\"artifact\":\"j1.json\""), text)
  }
}
