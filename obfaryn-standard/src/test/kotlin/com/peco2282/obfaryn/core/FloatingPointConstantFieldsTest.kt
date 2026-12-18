package com.peco2282.obfaryn.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * `floatingPointConstantFields` hoists each selected float/double literal out of its method body into
 * a synthesized `static final` field read with a single `GETSTATIC`, moving the per-value obfuscation
 * into a one-time `<clinit>` assignment. This gates the mechanism end to end: the hot method bodies
 * carry no floating-point literal, the synthesized fields exist (deduped per value) and are assigned
 * in `<clinit>`, values are preserved when the jar runs, and the default path is unaffected.
 */
class FloatingPointConstantFieldsTest {
  @TempDir lateinit var dir: Path

  private val results = mapOf<String, Any>(
    // radius(10.0) = 10*0.64 + 4.0; scale(2f) = 2*1.5; another() = 0.64; count() = 7
    "radius" to (10.0 * 0.64 + 4.0), "scale" to 3.0f, "another" to 0.64, "count" to 7,
  )

  private fun input(): Path {
    val source = dir.resolve("Calc.java")
    source.toFile().writeText(
      """
      package sample;
      public class Calc {
        public static double radius(double x) { return x * 0.64 + 4.0; }
        public static float scale(float v) { return v * 1.5f; }
        public static double another() { return 0.64; }
        public static int count() { return 7; }
      }
      """.trimIndent(),
    )
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "--release", "8", "-d", dir.toString(), source.toString()))
    return dir.resolve("in.jar").also { jarPath ->
      JarOutputStream(Files.newOutputStream(jarPath)).use { jar ->
        jar.putNextEntry(JarEntry("sample/Calc.class"))
        jar.write(Files.readAllBytes(dir.resolve("sample/Calc.class")))
        jar.closeEntry()
      }
    }
  }

  private fun config(hoist: Boolean, seed: Long) = ObfuscationConfig(
    platform = "generic", applicationPackages = listOf("sample"), seed = seed,
    renameClasses = false, renameMethods = false, renameFields = false, verifyOutput = true,
    stringEncryption = false, numberObfuscation = true, externalizeNumbers = false,
    floatingPointConstantFields = hoist,
  )

  private fun calcNode(jar: JarFile): ClassNode = ClassNode().also {
    ClassReader(jar.getInputStream(jar.getJarEntry("sample/Calc.class")).readBytes()).accept(it, 0)
  }

  /** Floating-point literals still present in method bodies other than the class initializer. */
  private fun bodyFpLiterals(node: ClassNode): List<Any> = node.methods
    .filterNot { it.name == "<clinit>" }
    .flatMap { method ->
      method.instructions.toArray().mapNotNull { insn ->
        when {
          insn is LdcInsnNode && (insn.cst is Float || insn.cst is Double) -> insn.cst
          insn is InsnNode && insn.opcode in intArrayOf(
            Opcodes.FCONST_0, Opcodes.FCONST_1, Opcodes.FCONST_2, Opcodes.DCONST_0, Opcodes.DCONST_1) -> insn.opcode
          else -> null
        }
      }
    }

  @Test fun hoistsFloatingPointLiteralsToFieldsAndPreservesValues() {
    val input = input()
    for (seed in listOf(0L, 1L, Long.MIN_VALUE)) {
      val output = dir.resolve("hoist-$seed.jar")
      Obfuscator(config(hoist = true, seed = seed)).obfuscate(input, output)

      JarFile(output.toFile()).use { jar ->
        val node = calcNode(jar)
        // No float/double literal remains in the hot method bodies — they left for the fields.
        assertTrue(bodyFpLiterals(node).isEmpty()) { "float/double literal still in a body: ${bodyFpLiterals(node)}" }
        // One synthesized field per distinct value: 0.64 (used twice, deduped), 4.0, 1.5f = 3.
        val synthesized = node.fields.filter { it.name.startsWith("obfFpConst") }
        assertEquals(3, synthesized.size) { "expected 3 deduped fields, got ${synthesized.map { it.name to it.desc }}" }
        val wanted = Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL
        synthesized.forEach {
          assertTrue(it.access and wanted == wanted) { "${it.name} must be private static final" }
          assertFalse(it.value != null) { "${it.name} must not carry a ConstantValue (would re-inline)" }
        }
        // Each field is assigned exactly once in <clinit>.
        val clinit = node.methods.single { it.name == "<clinit>" }
        val putNames = clinit.instructions.toArray().filterIsInstance<FieldInsnNode>()
          .filter { it.opcode == Opcodes.PUTSTATIC && it.name.startsWith("obfFpConst") }.map { it.name }
        assertEquals(synthesized.map { it.name }.sorted(), putNames.sorted())
      }

      URLClassLoader(arrayOf(output.toUri().toURL()), ClassLoader.getSystemClassLoader().parent).use { loader ->
        val type = loader.loadClass("sample.Calc")
        assertEquals(results["radius"], type.getMethod("radius", Double::class.javaPrimitiveType).invoke(null, 10.0), "seed=$seed radius")
        assertEquals(results["scale"], type.getMethod("scale", Float::class.javaPrimitiveType).invoke(null, 2.0f), "seed=$seed scale")
        assertEquals(results["another"], type.getMethod("another").invoke(null), "seed=$seed another")
        assertEquals(results["count"], type.getMethod("count").invoke(null), "seed=$seed count")
      }
    }
  }

  @Test fun defaultPathSynthesizesNoFieldsAndPreservesValues() {
    val input = input()
    val output = dir.resolve("inline.jar")
    Obfuscator(config(hoist = false, seed = 7)).obfuscate(input, output)
    JarFile(output.toFile()).use { jar ->
      assertTrue(calcNode(jar).fields.none { it.name.startsWith("obfFpConst") }) { "no field should be synthesized when off" }
    }
    URLClassLoader(arrayOf(output.toUri().toURL()), ClassLoader.getSystemClassLoader().parent).use { loader ->
      val type = loader.loadClass("sample.Calc")
      assertEquals(results["another"], type.getMethod("another").invoke(null))
    }
  }
}
