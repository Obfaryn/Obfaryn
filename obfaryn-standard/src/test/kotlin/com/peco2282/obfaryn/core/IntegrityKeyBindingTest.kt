package com.peco2282.obfaryn.core

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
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

  private fun config(binding: IntegrityKeyBinding, withKeys: Boolean = true): ObfuscationConfig {
    val (secret, public) = if (withKeys) keys() else (null to null)
    return ObfuscationConfig(
      integrityPrivateKey = secret, integrityPublicKey = public, integrityKeyBinding = binding,
      renameClasses = false, renameMethods = false, renameFields = false,
      stringEncryption = true, numberObfuscation = false, seed = 7)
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
