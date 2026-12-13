package com.peco2282.obfaryn.core

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/**
 * Covers `chainedKeys=LINEAR`: an in-order run still decodes correctly (the live accumulator cancels
 * the folded key term), while a decode lifted out of its flow — the accessor called with the stored
 * key constant, as a headless script copying one site would — recovers the wrong string. `OFF` leaves
 * the decode sites unchanged, so the same naive lift there recovers the literal.
 */
class ChainedKeysTest {
  @TempDir lateinit var dir: Path
  private val a = "secret-alpha-literal"
  private val b = "secret-bravo-literal"
  private val expected = a + b
  private val accessorDesc = "(Ljava/lang/String;II)Ljava/lang/String;"

  private fun config(chained: ChainedKeys) = ObfuscationConfig(
    chainedKeys = chained, renameClasses = false, renameMethods = false, renameFields = false,
    stringEncryption = true, numberObfuscation = false, seed = 7)

  /** `go()` returns a.concat(b): two string LDCs in one straight-line block -> a chained run of two. */
  private fun input(): Path {
    val writer = ClassWriter(0)
    writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "Sample", null, "java/lang/Object", null)
    writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "go", "()Ljava/lang/String;", null, null).apply {
      visitCode()
      visitLdcInsn(a)
      visitLdcInsn(b)
      visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false)
      visitInsn(Opcodes.ARETURN)
      visitMaxs(2, 0); visitEnd()
    }
    writer.visitEnd()
    val input = dir.resolve("input.jar")
    JarOutputStream(Files.newOutputStream(input)).use { out ->
      out.putNextEntry(JarEntry("Sample.class")); out.write(writer.toByteArray()); out.closeEntry()
    }
    return input
  }

  private fun go(jar: Path): String =
    URLClassLoader(arrayOf(jar.toUri().toURL()), platformClassLoader()).use {
      it.loadClass("Sample").getMethod("go").invoke(null) as String
    }

  private fun sampleBytes(jar: Path): ByteArray =
    JarFile(jar.toFile()).use { it.getInputStream(it.getJarEntry("Sample.class")).readBytes() }

  /** The (payload, storedKey, slot) each accessor call site passes, read straight from `go`. */
  private fun callSites(jar: Path): List<Triple<String, Int, Int>> {
    val node = ClassNode().also { ClassReader(sampleBytes(jar)).accept(it, 0) }
    val go = node.methods.single { it.name == "go" }
    val sites = mutableListOf<Triple<String, Int, Int>>()
    for (insn in go.instructions) {
      if (insn !is MethodInsnNode || insn.opcode != Opcodes.INVOKESTATIC) continue
      if (insn.owner != "Sample" || insn.desc != accessorDesc) continue
      val ints = mutableListOf<Int>(); var payload: String? = null
      var p = insn.previous
      while (p != null && (payload == null || ints.size < 2)) {
        if (p is LdcInsnNode) when (val c = p.cst) {
          is Int -> if (ints.size < 2) ints.add(c)
          is String -> if (payload == null) payload = c
        }
        p = p.previous
      }
      // Walking backward: the nearest int is the slot, the next is the stored key constant.
      sites.add(Triple(payload!!, ints[1], ints[0]))
    }
    return sites
  }

  /** Invokes the generated per-class accessor directly (the naive single-site lift). */
  private fun naiveLift(jar: Path): List<String> {
    URLClassLoader(arrayOf(jar.toUri().toURL()), platformClassLoader()).use { loader ->
      val sample = loader.loadClass("Sample")
      val accessor = sample.declaredMethods.single {
        it.parameterCount == 3 && it.returnType == String::class.java &&
          it.parameterTypes[0] == String::class.java &&
          it.parameterTypes[1] == Int::class.javaPrimitiveType &&
          it.parameterTypes[2] == Int::class.javaPrimitiveType
      }.apply { isAccessible = true }
      return callSites(jar).map { (payload, key, slot) ->
        runCatching { accessor.invoke(null, payload, key, slot) as String }.getOrElse { "<threw>" }
      }
    }
  }

  @Test fun offRunsAndNaiveLiftRecoversLiterals() {
    val off = dir.resolve("off.jar")
    Obfuscator(config(ChainedKeys.OFF)).obfuscate(input(), off)
    assertEquals(expected, go(off))
    // No chaining: the stored key is the real key, so calling the accessor standalone decodes fine.
    val lifted = naiveLift(off)
    assertEquals(2, lifted.size)
    assertEquals(setOf(a, b), lifted.toSet())
    // Determinism: a second OFF build is byte-identical.
    val repeat = dir.resolve("off-repeat.jar")
    Obfuscator(config(ChainedKeys.OFF)).obfuscate(input(), repeat)
    assertArrayEquals(Files.readAllBytes(off), Files.readAllBytes(repeat))
  }

  @Test fun linearRunsInOrderButNaiveLiftBreaks() {
    val off = dir.resolve("off.jar"); val linear = dir.resolve("linear.jar")
    Obfuscator(config(ChainedKeys.OFF)).obfuscate(input(), off)
    Obfuscator(config(ChainedKeys.LINEAR)).obfuscate(input(), linear)
    // In-order execution is unchanged: the live accumulator cancels the folded key term.
    assertEquals(expected, go(linear))
    // Chaining actually changed the emitted bytecode.
    assertFalse(sampleBytes(off).contentEquals(sampleBytes(linear)))
    // The naive single-site lift now recovers NEITHER literal (both sites are chained in one block).
    val lifted = naiveLift(linear)
    assertEquals(2, lifted.size)
    assertFalse(lifted.contains(a), "chained site must not decode standalone: $lifted")
    assertFalse(lifted.contains(b), "chained site must not decode standalone: $lifted")
  }

  @Test fun dominatorIsNotYetImplemented() {
    assertThrows(IllegalStateException::class.java) {
      Obfuscator(config(ChainedKeys.DOMINATOR)).obfuscate(input(), dir.resolve("dom.jar"))
    }
  }
}
