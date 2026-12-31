package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.jar.JarReader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class JarReaderTest {
  @TempDir lateinit var dir: Path

  private fun classBytes(name: String): ByteArray = ClassWriter(0).apply {
    visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
    visitEnd()
  }.toByteArray()

  private fun jar(vararg entries: Pair<String, ByteArray>): Path = dir.resolve("input.jar").also { path ->
    JarOutputStream(Files.newOutputStream(path)).use { out ->
      for ((name, data) in entries) {
        out.putNextEntry(JarEntry(name)); out.write(data); out.closeEntry()
      }
    }
  }

  @Test fun rejectsClassesStoredBelowAnotherRoot() {
    for (root in listOf("BOOT-INF/classes/", "WEB-INF/classes/")) {
      for (name in listOf("sample/App", "App")) {
        val input = jar("$root$name.class" to classBytes(name))
        val failure = assertThrows(IllegalArgumentException::class.java) { JarReader().read(input) }
        assertTrue("$root$name.class" in failure.message!!, failure.message)
        assertTrue("'$root'" in failure.message!!, failure.message)
        assertTrue("plain application JAR" in failure.message!!, failure.message)
      }
    }
  }

  @Test fun rejectsAPackagedApplicationWhoseClassesAreOnlyInNestedLibraries() {
    for (library in listOf("BOOT-INF/lib/app.jar", "WEB-INF/lib/app.jar", "WEB-INF/lib-provided/app.jar")) {
      val input = jar(library to byteArrayOf(1, 2, 3))
      val failure = assertThrows(IllegalArgumentException::class.java) { JarReader().read(input) }
      assertTrue(library in failure.message!!, failure.message)
      assertTrue("plain application JAR" in failure.message!!, failure.message)
    }
  }

  @Test fun doesNotCallAnotherNestedClassRootASpringBootJarOrWar() {
    val input = jar("templates/sample/App.class" to classBytes("sample/App"))
    val failure = assertThrows(IllegalArgumentException::class.java) { JarReader().read(input) }
    assertTrue("'templates/'" in failure.message!!, failure.message)
    assertFalse("Spring Boot" in failure.message!!, failure.message)
  }

  @Test fun readsRootClassesAndKeepsVersionedClassesAndNestedResourcesAsResources() {
    val versioned = classBytes("sample/App")
    val context = JarReader().read(jar(
      "sample/App.class" to classBytes("sample/App"),
      "RootClass.class" to classBytes("RootClass"),
      "META-INF/versions/9/sample/App.class" to versioned,
      "BOOT-INF/classes/application.yml" to byteArrayOf(1, 2, 3),
    ))
    assertEquals(setOf("sample/App", "RootClass"), context.classes.keys)
    assertTrue(versioned.contentEquals(context.resources.getValue("META-INF/versions/9/sample/App.class").data))
    assertFalse("sample/App.class" in context.resources)
    assertTrue("BOOT-INF/classes/application.yml" in context.resources)
  }
}
