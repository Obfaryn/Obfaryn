package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/**
 * [ResourceReferenceScanner] closes one of the keep-rule boundaries docs/semantic-validation.md
 * names: a renamed application class whose **original** name still appears in a retained config or
 * descriptor resource (a `plugin.yml` `main:`, a kotlin-reflect-by-name registry, ...) is a dangling
 * reference the services/manifest/reflection keeps do not cover. The unit tests pin the matching
 * rules (application + actually-renamed + whole-FQN boundaries, resources the engine already rewrites
 * skipped, binaries ignored); the integration test proves [Obfuscator] surfaces the warning on a
 * real build, and that a kept class does not trigger it.
 */
class ResourceReferenceScannerTest {
  @TempDir lateinit var dir: Path

  private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)

  @Test fun warnsOnlyForRenamedApplicationClassesNamedByOriginalName() {
    val renamed = mapOf("app/Service" to "a/b", "app/Helper" to "a/c")
    val resources = mapOf(
      "plugin.yml" to bytes("name: Demo\nmain: app.Service\n"),       // dangling -> warn
      "spring/beans.xml" to bytes("<bean class=\"app.Helper\"/>"),    // dangling -> warn
      "unrelated.txt" to bytes("nothing to see, app.Servicer only"),  // FooBar-style: must NOT match
    )
    val warnings = ResourceReferenceScanner.scan(resources, renamed)
    assertEquals2(2, warnings.size, warnings)
    assertTrue(warnings.any { it.contains("plugin.yml") && it.contains("app.Service -> a.b") }, warnings.toString())
    assertTrue(warnings.any { it.contains("spring/beans.xml") && it.contains("app.Helper -> a.c") }, warnings.toString())
    assertFalse(warnings.any { it.contains("unrelated.txt") }, warnings.toString())
  }

  @Test fun skipsResourcesTheEngineAlreadyRewritesOrAccountsFor() {
    val renamed = mapOf("app/Service" to "a/b")
    val resources = mapOf(
      "META-INF/services/app.Api" to bytes("app.Service"),      // services classes are kept, not renamed
      "app/Service.class" to bytes("app.Service"),              // compiled class, rewritten
      "META-INF/app.kotlin_module" to bytes("app.Service"),     // metadata remapper rewrites it
      "META-INF/MANIFEST.MF" to bytes("Main-Class: app.Service\n"),
      "META-INF/SIG.RSA" to bytes("app.Service"),               // stripped signature
    )
    assertTrue(ResourceReferenceScanner.scan(resources, renamed).isEmpty(),
      ResourceReferenceScanner.scan(resources, renamed).toString())
  }

  @Test fun ignoresBinaryResourcesAndEmptyRenameSet() {
    val renamed = mapOf("app/Service" to "a/b")
    val binary = byteArrayOf('a'.code.toByte(), 0, 'p'.code.toByte())  // has a NUL -> treated as binary
    assertTrue(ResourceReferenceScanner.scan(mapOf("blob.bin" to binary), renamed).isEmpty())
    assertTrue(ResourceReferenceScanner.scan(mapOf("plugin.yml" to bytes("app.Service")), emptyMap()).isEmpty())
  }

  @Test fun obfuscatorSurfacesTheWarningForAConfigReferencedClass() {
    val input = JavaJarFixture.compile(dir, mapOf(
      "demo/Plugin" to "package demo; public final class Plugin { public int run() { return 7; } }",
      "demo/Kept" to "package demo; public final class Kept { public int run() { return 9; } }",
    ))
    // A descriptor that names one class that will rename and one that is kept by an explicit rule.
    val withResource = addResource(input, "plugin.yml", "name: Demo\nmain: demo.Plugin\nhelper: demo.Kept\n")

    val output = dir.resolve("out.jar")
    val result = Obfuscator(
      ObfuscationConfig(applicationPackages = listOf("demo"), seed = 20261206L, excludeRenaming = listOf("demo/Kept"))
    ).obfuscate(withResource, output, null)

    assertTrue(result.warnings.any { it.contains("plugin.yml") && it.contains("demo.Plugin ->") },
      "expected a dangling-reference warning for demo.Plugin: ${result.warnings}")
    assertFalse(result.warnings.any { it.contains("demo.Kept ->") },
      "a kept class keeps its name and must not warn: ${result.warnings}")
  }

  private fun addResource(jar: Path, path: String, text: String): Path {
    val copy = dir.resolve("with-resource.jar")
    JarOutputStream(Files.newOutputStream(copy)).use { out ->
      JarFile(jar.toFile()).use { file ->
        file.entries().asSequence().forEach { entry ->
          out.putNextEntry(JarEntry(entry.name)); file.getInputStream(entry).use { it.copyTo(out) }; out.closeEntry()
        }
      }
      out.putNextEntry(JarEntry(path)); out.write(text.toByteArray(Charsets.UTF_8)); out.closeEntry()
    }
    return copy
  }

  private fun assertEquals2(expected: Int, actual: Int, context: Any) =
    assertTrue(expected == actual) { "expected $expected but was $actual: $context" }
}
