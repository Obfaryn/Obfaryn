package com.peco2282.obfaryn.bytecode

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode

class MethodNamesTest {
  private fun classWith(vararg methodNames: String): ClassNode {
    val node = ClassNode()
    node.name = "com/example/Target"
    for (name in methodNames) node.methods.add(MethodNode(Opcodes.ACC_PUBLIC, name, "()V", null, null))
    return node
  }

  @Test
  fun `returns the prefix when no method of that name exists`() {
    assertEquals("helper", classWith("foo", "bar").uniqueMethodName("helper"))
  }

  @Test
  fun `avoids every overload of a same-named method`() {
    // Two overloads of "helper" both occupy the name regardless of descriptor.
    val node = classWith("helper", "helper", "other")
    assertEquals("helper$1", node.uniqueMethodName("helper"))
  }

  @Test
  fun `keeps incrementing until a free name is found`() {
    val node = classWith("helper", "helper$1", "helper$2")
    assertEquals("helper$3", node.uniqueMethodName("helper"))
  }

  @Test
  fun `rejects a blank or illegal prefix`() {
    assertThrows(IllegalArgumentException::class.java) { classWith().uniqueMethodName("") }
    assertThrows(IllegalArgumentException::class.java) { classWith().uniqueMethodName("a/b") }
    assertThrows(IllegalArgumentException::class.java) { classWith().uniqueMethodName("a<init>") }
  }
}
