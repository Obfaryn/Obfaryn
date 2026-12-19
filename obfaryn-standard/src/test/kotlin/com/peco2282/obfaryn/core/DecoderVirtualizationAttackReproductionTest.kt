package com.peco2282.obfaryn.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.jar.JarEntry
import java.util.jar.JarInputStream
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * Attack reproduction / measurement for OSS-1 (decoder virtualization), run as a static, no-execution
 * recovery: it parses the obfuscated bytecode, lifts each string decode site's `(payload, keyShare,
 * slot)`, reconstructs the key from the PUBLIC OSS formula, and decodes with the PUBLIC OSS algorithm
 * — never loading or running the obfuscated program.
 *
 * It measures whether virtualizing the decoder changes static recoverability. The honest result it
 * pins down: with the open-source codec, virtualizing the decryptor does NOT reduce static recovery,
 * because the recovery reimplements the public algorithm and the per-site key material lives at the
 * call sites, untouched by the decoder's virtualization. What OSS-1 does change is that the plain
 * decode algorithm is no longer present in the shipped bytecode (so a tool that lifts the shipped
 * decoder, rather than reimplementing from source, now faces a virtual program). Renaming and numeric
 * obfuscation are off so the call-site constants are directly readable for the measurement.
 */
class DecoderVirtualizationAttackReproductionTest {
  @TempDir lateinit var dir: Path

  private val secrets = mapOf(
    "a" to "api-key-ALPHA-9931",
    "b" to "db://user:pw@prod-host:5432",
    "c" to "flag{static-recovery-works}",
  )
  private val accessorDescriptor = "(Ljava/lang/String;II)Ljava/lang/String;"

  // Reimplemented purely from the public RollingStringEncryptionCodec source (the inverse of encrypt).
  private fun publicDecode(payloadBase64: String, key: Int): String {
    val bytes = Base64.getDecoder().decode(payloadBase64)
    val chars = CharArray(bytes.size ushr 1)
    var state = key xor 0x6A09E667.toInt()
    for (i in chars.indices) {
      state = Integer.rotateLeft(state + i + 0x3C6EF372, 13) * -1640531527
      val cipher = ((bytes[i * 2].toInt() and 0xff) shl 8) or (bytes[i * 2 + 1].toInt() and 0xff)
      chars[i] = (cipher xor state xor (state ushr 16)).toChar()
      state = Integer.rotateLeft(state xor cipher, 7) + key + i
    }
    return String(chars)
  }

  // The public key-mixing formula (no key-seed / no key-chain): realKey == keyShare ^ literalContext.
  private fun literalContext(ownerHash: Int, slot: Int): Int =
    Integer.rotateLeft(ownerHash xor slot * 0x3C6EF35F, 13) * -1640531527

  private fun inputJar(): Path {
    val source = dir.resolve("Secrets.java")
    val body = secrets.entries.joinToString(" ") { "public static String ${it.key}() { return \"${it.value}\"; }" }
    Files.write(source, "public class Secrets { $body }".toByteArray())
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "--release", "17", "-d", dir.toString(), source.toString()))
    val jar = dir.resolve("in.jar")
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      out.putNextEntry(JarEntry("Secrets.class")); out.write(Files.readAllBytes(dir.resolve("Secrets.class"))); out.closeEntry()
    }
    return jar
  }

  private fun obfuscate(virtualizeDecoders: Boolean): Path {
    val out = dir.resolve("out-$virtualizeDecoders.jar")
    Obfuscator(ObfuscationConfig(numberObfuscation = false, renameClasses = false, renameMethods = false,
      renameFields = false, virtualizeDecoders = virtualizeDecoders)).obfuscate(inputJar(), out)
    return out
  }

  private fun classes(jar: Path): List<ClassNode> = buildList {
    JarInputStream(Files.newInputStream(jar)).use { stream ->
      var entry = stream.nextJarEntry
      while (entry != null) {
        if (entry.name.endsWith(".class")) ClassNode().also { ClassReader(stream.readBytes()).accept(it, 0); add(it) }
        entry = stream.nextJarEntry
      }
    }
  }

  private fun intOf(insn: AbstractInsnNode): Int? = when (insn) {
    is InsnNode -> if (insn.opcode in Opcodes.ICONST_M1..Opcodes.ICONST_5) insn.opcode - Opcodes.ICONST_0 else null
    is IntInsnNode -> if (insn.opcode == Opcodes.BIPUSH || insn.opcode == Opcodes.SIPUSH) insn.operand else null
    is LdcInsnNode -> insn.cst as? Int
    else -> null
  }

  // Static, no-execution recovery: lift (payload, keyShare, slot) at each accessor call and decode.
  private fun recover(jar: Path): Set<String> = buildSet {
    for (owner in classes(jar)) {
      val ownerHash = owner.name.hashCode()
      for (method in owner.methods) {
        val insns = method.instructions.toArray().filter { it.opcode >= 0 }
        insns.forEachIndexed { index, insn ->
          if (insn !is MethodInsnNode || insn.opcode != Opcodes.INVOKESTATIC ||
            insn.owner != owner.name || insn.desc != accessorDescriptor || index < 3) return@forEachIndexed
          val payload = (insns[index - 3] as? LdcInsnNode)?.cst as? String ?: return@forEachIndexed
          val keyShare = intOf(insns[index - 2]) ?: return@forEachIndexed
          val slot = intOf(insns[index - 1]) ?: return@forEachIndexed
          val realKey = keyShare xor literalContext(ownerHash, slot)
          runCatching { add(publicDecode(payload, realKey)) }
        }
      }
    }
  }

  private fun decoderShipsPlainAlgorithm(jar: Path): Boolean = classes(jar).any { owner ->
    owner.methods.any { method ->
      method.desc == "(Ljava/lang/String;I)Ljava/lang/String;" && method.access and Opcodes.ACC_SYNTHETIC != 0 &&
        method.instructions.toArray().any { it is MethodInsnNode && it.owner == "java/util/Base64" }
    }
  }

  @Test fun `static recovery succeeds equally with and without decoder virtualization`() {
    // Sanity: the reimplemented public decode is the true inverse of the public encrypt.
    val codec = com.peco2282.obfaryn.transformer.RollingStringEncryptionCodec()
    val sample = codec.encrypt("round-trip-check", 0x1234)
    assertEquals("round-trip-check", publicDecode(sample.payload, sample.key))

    val baseline = obfuscate(virtualizeDecoders = false)
    val virtualized = obfuscate(virtualizeDecoders = true)
    val expected = secrets.values.toSet()
    val fromBaseline = recover(baseline)
    val fromVirtualized = recover(virtualized)

    println("[OSS-1 measurement] expected secrets: ${expected.size}")
    println("[OSS-1 measurement] statically recovered, baseline:    ${fromBaseline.intersect(expected).size}/${expected.size}")
    println("[OSS-1 measurement] statically recovered, virtualized: ${fromVirtualized.intersect(expected).size}/${expected.size}")
    println("[OSS-1 measurement] decoder ships plain algorithm, baseline:    ${decoderShipsPlainAlgorithm(baseline)}")
    println("[OSS-1 measurement] decoder ships plain algorithm, virtualized: ${decoderShipsPlainAlgorithm(virtualized)}")

    // The core honest finding: with the open-source codec, static recovery is unchanged by OSS-1.
    assertTrue(fromBaseline.containsAll(expected)) { "baseline recovered ${fromBaseline.intersect(expected)}" }
    assertTrue(fromVirtualized.containsAll(expected)) { "virtualized recovered ${fromVirtualized.intersect(expected)}" }
    // What OSS-1 does change: the plain decode algorithm is gone from the shipped bytecode.
    assertTrue(decoderShipsPlainAlgorithm(baseline)) { "baseline decryptor should contain the plain algorithm" }
    assertFalse(decoderShipsPlainAlgorithm(virtualized)) { "virtualized decryptor should not ship the plain algorithm" }
  }
}
