package com.peco2282.obfaryn.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarInputStream
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * OSS-1: virtualize the injected runtime decoders. With `virtualizeDecoders`, the per-class string
 * decryptor (descriptor `(String,int)->String`) is replaced by a virtual-program stub that routes
 * through a generated interpreter, so extracting the stored key no longer lets decryption be
 * reproduced from plain bytecode. The decryptor's existing per-site cache is untouched, so strings
 * still decode to the same values. Renaming and numeric obfuscation are disabled here only to keep
 * the decryptor's descriptor and the interpreter's `execute*` entry inspectable.
 */
class DecoderVirtualizationTest {
  @TempDir lateinit var dir: Path

  private val decryptorDescriptor = "(Ljava/lang/String;I)Ljava/lang/String;"

  private fun inputJar(): Path {
    val source = dir.resolve("Greeter.java")
    Files.write(source, "public class Greeter { public static String hello() { return \"obf-string-roundtrip-42\"; } }".toByteArray())
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "--release", "17", "-d", dir.toString(), source.toString()))
    val jar = dir.resolve("in.jar")
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      out.putNextEntry(JarEntry("Greeter.class"))
      out.write(Files.readAllBytes(dir.resolve("Greeter.class")))
      out.closeEntry()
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

  // The injected string decryptor is the synthetic method with the (String,int)->String descriptor.
  private fun decryptorRoutesThroughInterpreter(jar: Path): Boolean = classes(jar).any { owner ->
    owner.methods.any { method ->
      method.desc == decryptorDescriptor && method.access and Opcodes.ACC_SYNTHETIC != 0 &&
        method.instructions.toArray().any { it is MethodInsnNode && it.name.startsWith("execute") }
    }
  }

  private fun hasDecryptor(jar: Path): Boolean = classes(jar).any { owner ->
    owner.methods.any { it.desc == decryptorDescriptor && it.access and Opcodes.ACC_SYNTHETIC != 0 }
  }

  private fun hello(jar: Path): Any? =
    URLClassLoader(arrayOf(jar.toUri().toURL()), platformClassLoader()).use {
      it.loadClass("Greeter").getMethod("hello").invoke(null)
    }

  @Test fun `decoder virtualization replaces the string decryptor with a virtual program`() {
    val plain = obfuscate(virtualizeDecoders = false)
    val virtualized = obfuscate(virtualizeDecoders = true)
    assertTrue(hasDecryptor(plain)) { "string encryption should inject a decryptor" }
    assertFalse(decryptorRoutesThroughInterpreter(plain)) { "decryptor should be plain without the flag" }
    assertTrue(decryptorRoutesThroughInterpreter(virtualized)) { "decryptor should be virtualized with the flag" }
  }

  @Test fun `strings still decode to the same value after decoder virtualization`() {
    assertEquals("obf-string-roundtrip-42", hello(obfuscate(virtualizeDecoders = false)))
    assertEquals("obf-string-roundtrip-42", hello(obfuscate(virtualizeDecoders = true)))
  }
}
