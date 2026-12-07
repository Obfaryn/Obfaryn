package com.peco2282.obfaryn.core

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/** The JAR and its mapping are published together; a failure restores the previous output. */
class ObfuscatorOutputTransactionTest {
  private fun greeterBytes(): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(V1_8, ACC_PUBLIC, "api/Greeter", null, "java/lang/Object", null)
    cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode(); visitVarInsn(ALOAD, 0); visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(RETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.visitEnd()
    return cw.toByteArray()
  }

  private fun inputJar(dir: Path): Path {
    val path = dir.resolve("api.jar")
    JarOutputStream(Files.newOutputStream(path)).use { out ->
      out.putNextEntry(JarEntry("api/Greeter.class")); out.write(greeterBytes()); out.closeEntry()
    }
    return path
  }

  private val config = ObfuscationConfig(
    applicationPackages = listOf("api"), stringEncryption = false, numberObfuscation = false,
    verifyOutput = true, seed = 1,
  )

  private fun leftovers(dir: Path): List<String> = Files.list(dir).use { stream ->
    stream.map { it.fileName.toString() }.filter { it.startsWith(".obfaryn-") }
      .collect(java.util.stream.Collectors.toList<String>())
  }

  @Test fun failedMappingWriteKeepsThePreviousJarAndLeavesNoTemporaryFiles(@TempDir dir: Path) {
    val output = dir.resolve("api-out.jar")
    Files.write(output, "previous output".toByteArray())
    val blocker = dir.resolve("blocker")
    Files.write(blocker, "a file, not a directory".toByteArray())

    assertThrows(Exception::class.java) {
      Obfuscator(config).obfuscate(inputJar(dir), output, blocker.resolve("api.mapping.txt"))
    }

    assertEquals("previous output", String(Files.readAllBytes(output))) {
      "the previous output survives a run whose mapping could not be written"
    }
    assertEquals(emptyList<String>(), leftovers(dir))
  }

  @Test fun successfulRunPublishesJarAndMappingWithoutTemporaryFiles(@TempDir dir: Path) {
    val output = dir.resolve("api-out.jar")
    Files.write(output, "previous output".toByteArray())
    val mapping = dir.resolve("api.mapping.txt")

    val result = Obfuscator(config).obfuscate(inputJar(dir), output, mapping)

    assertTrue(JarFile(output.toFile()).use { it.entries().hasMoreElements() }) { "the previous file was replaced by a JAR" }
    assertEquals(mapping, result.mapping)
    assertTrue(String(Files.readAllBytes(mapping)).contains("api/Greeter -> "))
    assertEquals(emptyList<String>(), leftovers(dir))
  }

  @Test fun dryRunTouchesNeitherOutputNorMapping(@TempDir dir: Path) {
    val output = dir.resolve("api-out.jar")
    Files.write(output, "previous output".toByteArray())
    Obfuscator(config.copy(dryRun = true)).obfuscate(inputJar(dir), output, dir.resolve("api.mapping.txt"))
    assertEquals("previous output", String(Files.readAllBytes(output)))
    assertFalse(Files.exists(dir.resolve("api.mapping.txt")))
    assertEquals(emptyList<String>(), leftovers(dir))
  }
}
