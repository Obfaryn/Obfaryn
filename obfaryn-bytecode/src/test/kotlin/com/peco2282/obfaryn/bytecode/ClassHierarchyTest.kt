package com.peco2282.obfaryn.bytecode

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarOutputStream

class ClassHierarchyTest {
  private fun node(name: String, superName: String?, vararg interfaces: String, access: Int = Opcodes.ACC_PUBLIC): ClassNode {
    val n = ClassNode()
    n.name = name
    n.superName = superName
    n.interfaces = interfaces.toMutableList()
    n.access = access
    return n
  }

  // I (interface); A extends Object implements I; B extends A; C extends Missing (unresolvable).
  private fun hierarchy() = ClassHierarchy(
    mapOf(
      "I" to node("I", "java/lang/Object", access = Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE),
      "A" to node("A", "java/lang/Object", "I"),
      "B" to node("B", "A"),
      "C" to node("C", "Missing"),
    ),
    emptyList(),
  )

  @Test
  fun `isAssignable covers subclass, interface and self`() {
    hierarchy().use { h ->
      assertTrue(h.isAssignable("A", "B"), "B is an A")
      assertTrue(h.isAssignable("I", "B"), "B implements I (via A)")
      assertTrue(h.isAssignable("B", "B"), "reflexive")
      assertTrue(h.isAssignable("java/lang/Object", "B"), "everything is an Object")
      assertFalse(h.isAssignable("B", "A"), "A is not a B")
    }
  }

  @Test
  fun `isAssignable accepts dotted names and handles arrays`() {
    hierarchy().use { h ->
      assertTrue(h.isAssignable("java.lang.Object", "B"), "dotted name normalized")
      assertTrue(h.isAssignable("java/lang/Object", "[I"), "array is an Object")
      assertTrue(h.isAssignable("java/lang/Cloneable", "[Ljava/lang/String;"), "array is Cloneable")
      assertTrue(h.isAssignable("[Ljava/lang/Object;", "[Ljava/lang/String;"), "array covariance")
    }
  }

  @Test
  fun `lookup is total and returns null for a missing class`() {
    hierarchy().use { h ->
      assertNull(h.lookup("does/not/Exist"))
      val a = h.lookup("A")
      assertEquals("java/lang/Object", a?.superName)
      assertTrue(a?.interfaces?.contains("I") == true)
    }
  }

  @Test
  fun `commonSuperClass finds the nearest shared class`() {
    hierarchy().use { h ->
      assertEquals("A", h.commonSuperClass("A", "B"))
      assertEquals("A", h.commonSuperClass("B", "A"))
      // B implements I, so I is itself a supertype of B and is returned directly.
      assertEquals("I", h.commonSuperClass("B", "I"))
    }
  }

  @Test
  fun `strict queries throw when a class on the path is unresolvable`() {
    hierarchy().use { h ->
      // Resolving B against C forces walking C's parents, which include the unresolvable "Missing".
      assertThrows(IllegalStateException::class.java) { h.isAssignable("B", "C") }
    }
  }

  @Test
  fun `constructor rejects a later bad classpath entry without leaking earlier archives`(@TempDir dir: Path) {
    val good = dir.resolve("good.jar").also { JarOutputStream(Files.newOutputStream(it)).close() }
    val missing = dir.resolve("missing.jar")
    // The valid jar (opened first) must not be leaked when the later entry fails; the constructor
    // closes it before throwing. We can at least assert the construction is rejected.
    assertThrows(IllegalArgumentException::class.java) {
      ClassHierarchy(emptyMap(), listOf(good, missing))
    }
    // The good jar can still be deleted, i.e. its handle was released (reliable on POSIX; on Windows
    // an open handle would block this).
    assertTrue(Files.deleteIfExists(good))
  }
}
