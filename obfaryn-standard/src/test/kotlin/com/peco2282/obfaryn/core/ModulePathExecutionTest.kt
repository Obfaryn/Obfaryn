package com.peco2282.obfaryn.core

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.readText

/**
 * End-to-end regression for `module-info.class` rewriting under `--flatten-packages`.
 *
 * [ModuleDescriptorRenamingTest] proves the rewrite at the ASM-node level; this test proves the
 * rewritten descriptor is still internally consistent to the JVM's module system by running the
 * obfuscated JAR **on the module path**. An explicit module whose only service provider is wired
 * through `uses`/`provides` (not a `META-INF/services` resource) resolves and loads that provider
 * only if the rewritten `provides`/`uses`/`exports` directives still name packages and classes that
 * exist in the obfuscated module, so a successful run exercises the whole rewrite at once.
 *
 * Running on the module path is otherwise not part of the repeatable suite; this is the minimal
 * fixture that puts it there. It spawns the test JDK's own `java`, which is present on JDK 9+.
 */
class ModulePathExecutionTest {
  @TempDir lateinit var dir: Path

  private val sources = mapOf(
    "module-info" to """
      module test.app {
        uses fixture.app.Service;
        provides fixture.app.Service with fixture.app.Impl;
        exports fixture.app;
      }
    """.trimIndent(),
    "fixture/app/Service" to """
      package fixture.app;
      public interface Service { String greet(); }
    """.trimIndent(),
    "fixture/app/Impl" to """
      package fixture.app;
      public final class Impl implements Service {
        public Impl() {}
        public String greet() { return "hi-module"; }
      }
    """.trimIndent(),
    "fixture/app/Main" to """
      package fixture.app;
      import java.util.ServiceLoader;
      public final class Main {
        public static void main(String[] args) {
          Service s = ServiceLoader.load(Service.class).findFirst().orElseThrow();
          System.out.println(s.greet());
        }
      }
    """.trimIndent(),
  )

  /** Compiles the modular sources (module-info at the source root) into one explicit-module JAR. */
  private fun compileModularJar(): Path {
    val srcDir = dir.resolve("src")
    val files = sources.map { (name, source) ->
      srcDir.resolve("$name.java").also { Files.createDirectories(it.parent); Files.write(it, source.toByteArray()) }
    }
    val classes = dir.resolve("classes"); Files.createDirectories(classes)
    val args = listOf("--release", "17", "-d", classes.toString()) + files.map(Path::toString)
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, *args.toTypedArray()),
      "modular fixture must compile")
    val jar = dir.resolve("module.jar")
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      Files.walk(classes).use { paths ->
        paths.filter { it.toString().endsWith(".class") }.sorted().forEach {
          out.putNextEntry(JarEntry(classes.relativize(it).toString().replace('\\', '/')))
          out.write(Files.readAllBytes(it)); out.closeEntry()
        }
      }
    }
    return jar
  }

  @Test fun `obfuscated module with flattened packages resolves and runs on the module path`() {
    val input = compileModularJar()
    val output = dir.resolve("out.jar")
    val result = Obfuscator(
      ObfuscationConfig(
        applicationPackages = listOf("fixture"),
        renameClasses = true,
        flattenPackages = true,
        targetPackage = "flat",
        verifyOutput = true,
        seed = 11,
      )
    ).obfuscate(input, output)

    // The package was fully relocated, so the rewrite applied (no "not rewritten" warning).
    assertTrue(result.warnings.none { "not rewritten" in it }, result.warnings.toString())

    // Main's obfuscated internal name, read from the mapping, as a module-path main class. The
    // module's own name `test.app` is intentionally never rewritten.
    val mapping = requireNotNull(result.mapping).readText()
    val mainInternal = Regex("""(?m)^fixture/app/Main -> (\S+)$""").find(mapping)?.groupValues?.get(1)
      ?: fail("mapping must record fixture/app/Main's rename:\n$mapping")
    assertTrue(mainInternal.startsWith("flat/"), "Main should have moved into the flat package: $mainInternal")
    val mainDotted = mainInternal.replace('/', '.')

    val java = Paths.get(System.getProperty("java.home"), "bin", "java").toString()
    val process = ProcessBuilder(java, "-p", output.toString(), "-m", "test.app/$mainDotted")
      .redirectErrorStream(true).start()
    val stdout = process.inputStream.bufferedReader().readText()
    assertTrue(process.waitFor(60, TimeUnit.SECONDS), "module-path run timed out:\n$stdout")
    assertEquals(0, process.exitValue(), "module-path run failed:\n$stdout")
    // The provider loaded through the rewritten provides/uses directives and ran.
    assertTrue(stdout.contains("hi-module"), "expected provider output; got:\n$stdout")
  }
}
