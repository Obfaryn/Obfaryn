package com.peco2282.obfaryn.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * External-storage mode for string encryption: encrypted payloads move out of the class constant
 * pool into one archive resource read at run time by the injected [ConstantStore]. These tests gate
 * the mechanism end to end — behavior is preserved, the store resource and reader are present, the
 * application class carries no string constants, and the default inline mode is unaffected.
 */
class ExternalConstantStoreTest {
  @TempDir lateinit var dir: Path

  // Archive paths of the injected reader and its store, mirroring ConstantStore.RESOURCE / its name.
  private val storeResource = "META-INF/obfaryn/c0"
  private val readerClass = "com/peco2282/obfaryn/runtime/ConstantStore.class"

  private val values = mapOf(
    "a" to "alpha secret value",
    "b" to "beta 日本語 value",
    "c" to "gamma 😀 emoji",
    "empty" to "",
  )

  private fun input(): Path {
    val source = dir.resolve("App.java")
    source.toFile().writeText(
      """
      package sample;
      public class App {
        public static String a() { return "alpha secret value"; }
        public static String b() { return "beta 日本語 value"; }
        public static String c() { return "gamma 😀 emoji"; }
        public static String empty() { return ""; }
      }
      """.trimIndent(),
    )
    assertEquals(
      0,
      ToolProvider.getSystemJavaCompiler().run(null, null, null,
        "--release", "8", "-d", dir.toString(), source.toString()),
    )
    return dir.resolve("in.jar").also { input ->
      JarOutputStream(Files.newOutputStream(input)).use { jar ->
        jar.putNextEntry(JarEntry("sample/App.class"))
        jar.write(Files.readAllBytes(dir.resolve("sample/App.class")))
        jar.closeEntry()
      }
    }
  }

  private fun config(external: Boolean, seed: Long) = ObfuscationConfig(
    platform = "generic", applicationPackages = listOf("sample"), seed = seed,
    renameClasses = false, renameMethods = false, renameFields = false, verifyOutput = true,
    externalizeStrings = external,
  )

  private fun stringConstants(jar: JarFile): List<String> {
    val node = ClassNode()
    ClassReader(jar.getInputStream(jar.getJarEntry("sample/App.class")).readBytes()).accept(node, 0)
    return node.methods.flatMap { method ->
      method.instructions.toArray().filterIsInstance<LdcInsnNode>().mapNotNull { it.cst as? String }
    }
  }

  @Test
  fun externalizesPayloadsPreservesBehaviorAndInjectsTheReader() {
    val input = input()
    for (seed in listOf(0L, 1L, Long.MIN_VALUE)) {
      val output = dir.resolve("external-$seed.jar")
      val result = Obfuscator(config(external = true, seed = seed)).obfuscate(input, output)
      assertTrue(result.stringsEncrypted > 0, "nothing was encrypted")

      JarFile(output.toFile()).use { jar ->
        assertNotNull(jar.getJarEntry(storeResource), "store resource missing")
        assertNotNull(jar.getJarEntry(readerClass), "reader class missing")
        // Every encrypted payload left the application class's constant pool for the store.
        assertTrue(stringConstants(jar).isEmpty(), "application class still carries string constants")
      }

      val report = result.transformerReports.single { it.id == "constant-store" }
      assertEquals(1L, report.metrics["constantStoreReaderInjected"])
      assertTrue((report.metrics["constantStoreBytes"] ?: 0L) > 0L, "empty store")

      URLClassLoader(arrayOf(output.toUri().toURL()), platformClassLoader()).use { loader ->
        val type = loader.loadClass("sample.App")
        for ((method, expected) in values) {
          assertEquals(expected, type.getMethod(method).invoke(null), "seed=$seed method=$method")
        }
      }
    }
  }

  @Test
  fun inlineModeIsUnaffectedAndCarriesPayloadsInThePool() {
    val input = input()
    val output = dir.resolve("inline.jar")
    val result = Obfuscator(config(external = false, seed = 7)).obfuscate(input, output)
    assertTrue(result.stringsEncrypted > 0)
    assertFalse(result.transformerReports.any { it.id == "constant-store" }, "store pass ran while off")

    JarFile(output.toFile()).use { jar ->
      assertNull(jar.getJarEntry(storeResource), "store resource leaked")
      assertNull(jar.getJarEntry(readerClass), "reader leaked")
      // Inline mode still carries encrypted payloads as constant-pool string entries.
      assertTrue(stringConstants(jar).isNotEmpty(), "inline mode dropped its payloads")
    }

    URLClassLoader(arrayOf(output.toUri().toURL()), platformClassLoader()).use { loader ->
      val type = loader.loadClass("sample.App")
      for ((method, expected) in values) assertEquals(expected, type.getMethod(method).invoke(null))
    }
  }

  private val numbers = mapOf<String, Any>(
    "i" to 1234567, "l" to 9_000_000_000L, "f" to 3.5f, "d" to 2.718281828,
  )

  private fun numericInput(): Path {
    val source = dir.resolve("Nums.java")
    source.toFile().writeText(
      """
      package sample;
      public class Nums {
        public static int i() { return 1234567; }
        public static long l() { return 9000000000L; }
        public static float f() { return 3.5f; }
        public static double d() { return 2.718281828; }
      }
      """.trimIndent(),
    )
    assertEquals(
      0,
      ToolProvider.getSystemJavaCompiler().run(null, null, null,
        "--release", "8", "-d", dir.toString(), source.toString()),
    )
    return dir.resolve("nums.jar").also { input ->
      JarOutputStream(Files.newOutputStream(input)).use { jar ->
        jar.putNextEntry(JarEntry("sample/Nums.class"))
        jar.write(Files.readAllBytes(dir.resolve("sample/Nums.class")))
        jar.closeEntry()
      }
    }
  }

  @Test
  fun externalizesNumericConstantsAndPreservesValues() {
    val input = numericInput()
    for (seed in listOf(0L, 1L, Long.MIN_VALUE)) {
      val output = dir.resolve("numbers-$seed.jar")
      // Numbers only: string encryption off, so the store holds numeric values alone.
      val config = ObfuscationConfig(
        platform = "generic", applicationPackages = listOf("sample"), seed = seed,
        renameClasses = false, renameMethods = false, renameFields = false, verifyOutput = true,
        stringEncryption = false, numberObfuscation = true, externalizeNumbers = true,
      )
      val result = Obfuscator(config).obfuscate(input, output)
      assertTrue(result.constantsObfuscated > 0, "nothing was externalized")

      JarFile(output.toFile()).use { jar ->
        assertNotNull(jar.getJarEntry(storeResource), "store resource missing")
        assertNotNull(jar.getJarEntry(readerClass), "reader class missing")
      }
      val report = result.transformerReports.single { it.id == "constant-store" }
      assertTrue((report.metrics["constantStoreBytes"] ?: 0L) > 0L, "empty store")

      URLClassLoader(arrayOf(output.toUri().toURL()), platformClassLoader()).use { loader ->
        val type = loader.loadClass("sample.Nums")
        for ((method, expected) in numbers) {
          assertEquals(expected, type.getMethod(method).invoke(null), "seed=$seed method=$method")
        }
      }
    }
  }
}
