package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.integrity.IntegrityKeyBindingSource
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/**
 * Covers `integrityKeyBinding=KEY`: an untampered sealed archive decodes byte-for-byte as before,
 * and the seed term is load-bearing — tampering corrupts decryption even when the `verify` check is
 * neutralized, which a `DETECT` build (no binding) does not do.
 */
class IntegrityKeyBindingTest {
  @TempDir lateinit var dir: Path
  private val message = "the-secret-message-literal"

  private fun keys(): Pair<Path, Path> {
    val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val secret = dir.resolve("private.der"); val public = dir.resolve("public.der")
    Files.write(secret, pair.private.encoded); Files.write(public, pair.public.encoded)
    return secret to public
  }

  private fun config(binding: IntegrityKeyBinding, withKeys: Boolean = true, rename: Boolean = false): ObfuscationConfig {
    val (secret, public) = if (withKeys) keys() else (null to null)
    return ObfuscationConfig(
      integrityPrivateKey = secret, integrityPublicKey = public, integrityKeyBinding = binding,
      renameClasses = rename, renameMethods = rename, renameFields = rename,
      // Keeps the entry point callable by name; generated classes such as the key carrier are renamed.
      excludeRenaming = listOf("Sample"),
      stringEncryption = true, numberObfuscation = rename, seed = 7)
  }

  private fun input(): Path {
    val writer = ClassWriter(0)
    writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "Sample", null, "java/lang/Object", null)
    writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "message", "()Ljava/lang/String;", null, null).apply {
      visitCode(); visitLdcInsn(message); visitInsn(Opcodes.ARETURN); visitMaxs(1, 0); visitEnd()
    }
    writer.visitEnd()
    val input = dir.resolve("input.jar")
    JarOutputStream(Files.newOutputStream(input)).use { out ->
      for ((name, bytes) in listOf("Sample.class" to writer.toByteArray(), "data.txt" to byteArrayOf(1, 2, 3))) {
        out.putNextEntry(JarEntry(name)); out.write(bytes); out.closeEntry()
      }
    }
    return input
  }

  private fun message(jar: Path): String =
    URLClassLoader(arrayOf(jar.toUri().toURL()), platformClassLoader()).use {
      it.loadClass("Sample").getMethod("message").invoke(null) as String
    }

  private fun rewrite(source: Path, name: String, edit: (MutableMap<String, ByteArray>) -> Unit): Path {
    val entries = JarFile(source.toFile()).use { jar ->
      jar.entries().toList().filterNot { it.isDirectory }
        .associate { it.name to jar.getInputStream(it).use { s -> s.readBytes() } }.toMutableMap()
    }
    edit(entries)
    val output = dir.resolve(name)
    JarOutputStream(Files.newOutputStream(output)).use { out ->
      for ((path, bytes) in entries) { out.putNextEntry(JarEntry(path)); out.write(bytes); out.closeEntry() }
    }
    return output
  }

  /** Blanks the integrity helper's `verify` body, simulating an attacker NOPing the single check. */
  private fun neutralizeVerify(entries: MutableMap<String, ByteArray>) {
    val helperEntry = entries.keys.single { it.startsWith("obfaryn/integrity/") && it.endsWith(".class") }
    val node = ClassNode().also { ClassReader(entries.getValue(helperEntry)).accept(it, 0) }
    val verify = node.methods.single { it.name == "verify" && it.desc == "(Ljava/lang/Class;Ljava/lang/String;)V" }
    verify.instructions = InsnList().apply { add(InsnNode(Opcodes.RETURN)) }
    verify.tryCatchBlocks = mutableListOf()
    verify.localVariables = mutableListOf()
    entries[helperEntry] = ClassWriter(ClassWriter.COMPUTE_MAXS).also { node.accept(it) }.toByteArray()
  }

  @Test fun keyModeDecodesCorrectlyAndReproducibly() {
    val config = config(IntegrityKeyBinding.KEY)
    val output = dir.resolve("key.jar")
    Obfuscator(config).obfuscate(input(), output)
    assertEquals(message, message(output))
    // The plaintext must not survive, so the decode path (and its seed term) is really exercised.
    val sample = JarFile(output.toFile()).use { it.getInputStream(it.getJarEntry("Sample.class")).readBytes() }
    assertFalse(String(sample, Charsets.ISO_8859_1).contains(message))
    val repeated = dir.resolve("key-repeat.jar")
    Obfuscator(config).obfuscate(input(), repeated)
    assertArrayEquals(Files.readAllBytes(output), Files.readAllBytes(repeated))
  }

  /** Renaming replaces the carrier's class node and name, which used to leave its constant unbaked. */
  @Test fun keyModeFollowsTheCarrierThroughRenaming() {
    val config = config(IntegrityKeyBinding.KEY, rename = true)
    val output = dir.resolve("key-renamed.jar")
    val result = Obfuscator(config).obfuscate(input(), output)
    val carrier = JarFile(output.toFile()).use { jar ->
      jar.entries().toList().filter { it.name.endsWith(".class") }
        .map { entry -> ClassNode().also { ClassReader(jar.getInputStream(entry).readBytes()).accept(it, 0) } }
        .single { node -> node.methods.any { method ->
          method.instructions.any { it is MethodInsnNode && it.name == "keySeed" && it.desc == "()I" } } }.name
    }
    assertTrue(Files.readAllLines(result.mapping!!).any { it.startsWith("obf/S") && it.endsWith(" -> $carrier") }) {
      "the key carrier itself must be renamed, but it is $carrier"
    }
    assertEquals(message, message(output))
    val repeated = dir.resolve("key-renamed-repeat.jar")
    Obfuscator(config).obfuscate(input(), repeated)
    assertArrayEquals(Files.readAllBytes(output), Files.readAllBytes(repeated))
    // Still bound to the digest: with verify disabled, tampering alone must break decoding.
    val tampered = rewrite(output, "key-renamed-tampered.jar") {
      neutralizeVerify(it); it["data.txt"] = byteArrayOf(9, 9, 9)
    }
    assertNotEquals(message, message(tampered))
  }

  /** Output that could only decode to garbage must not be published as a success. */
  @Test fun bakeFailsWhenTheWrittenCarrierLostItsSeedCall() {
    fun method() = MethodNode(Opcodes.ACC_STATIC, "mix", "(I)I", null, null)
    fun carrier(name: String, method: MethodNode) = ClassNode().apply { this.name = name; methods.add(method) }
    val emitted = method()
    val source = IntegrityKeyBindingSource(1, "obfaryn/integrity/V1")
    source.emitSeedCorrection(carrier("obf/Carrier", emitted), emitted)
    source.rebind(listOf(carrier("a", emitted))) { "obf/Carrier" }
    assertEquals(setOf("a"), source.carrierClasses)
    source.bake(2)
    assertEquals(1 xor 2, (emitted.instructions.first as LdcInsnNode).cst)
    // A renamed copy without the call: the original, which still has it, must not vouch for the copy.
    source.rebind(listOf(carrier("b", method()))) { "a" }
    assertThrows(IllegalStateException::class.java) { source.bake(2) }
  }

  @Test fun offAndDetectAreByteIdenticalAndKeyDiffers() {
    val off = dir.resolve("off.jar"); val detect = dir.resolve("detect.jar"); val key = dir.resolve("key.jar")
    // Shared key pair so the only difference is the binding mode.
    val (secret, public) = keys()
    fun run(binding: IntegrityKeyBinding, out: Path) = Obfuscator(ObfuscationConfig(
      integrityPrivateKey = secret, integrityPublicKey = public, integrityKeyBinding = binding,
      renameClasses = false, renameMethods = false, renameFields = false,
      stringEncryption = true, numberObfuscation = false, seed = 7)).obfuscate(input(), out)
    run(IntegrityKeyBinding.OFF, off); run(IntegrityKeyBinding.DETECT, detect); run(IntegrityKeyBinding.KEY, key)
    assertArrayEquals(Files.readAllBytes(off), Files.readAllBytes(detect))
    assertFalse(Files.readAllBytes(off).contentEquals(Files.readAllBytes(key)))
    assertEquals(message, message(off))
    assertEquals(message, message(key))
  }

  @Test fun keyRequiresIntegrityKeys() {
    assertThrows(IllegalArgumentException::class.java) {
      Obfuscator(config(IntegrityKeyBinding.KEY, withKeys = false)).obfuscate(input(), dir.resolve("bad.jar"))
    }
  }

  @Test fun seedTermIsLoadBearingUnderNeutralizedVerify() {
    // KEY: even with verify disabled, tampering a non-carrier entry corrupts the key -> wrong output.
    val key = dir.resolve("key.jar")
    Obfuscator(config(IntegrityKeyBinding.KEY)).obfuscate(input(), key)
    val tamperedKey = rewrite(key, "key-tampered.jar") {
      neutralizeVerify(it); it["data.txt"] = byteArrayOf(9, 9, 9)
    }
    assertNotEquals(message, message(tamperedKey))
    // DETECT: no binding, so with verify disabled the same tamper leaves decoding intact.
    val detect = dir.resolve("detect.jar")
    Obfuscator(config(IntegrityKeyBinding.DETECT)).obfuscate(input(), detect)
    val tamperedDetect = rewrite(detect, "detect-tampered.jar") {
      neutralizeVerify(it); it["data.txt"] = byteArrayOf(9, 9, 9)
    }
    assertEquals(message, message(tamperedDetect))
  }
}
