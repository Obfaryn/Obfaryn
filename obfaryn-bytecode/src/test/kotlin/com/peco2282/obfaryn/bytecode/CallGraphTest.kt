package com.peco2282.obfaryn.bytecode

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode

class CallGraphTest {
  // Builds class C with methods that call each other: entry -> helper -> leaf, plus an unreachable island.
  private fun classes(): Map<String, ClassNode> {
    val c = ClassNode().apply { name = "C" }
    fun m(name: String, calls: String?): MethodNode {
      val mn = MethodNode(Opcodes.ACC_STATIC, name, "()V", null, null)
      if (calls != null) mn.instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "C", calls, "()V", false))
      mn.instructions.add(org.objectweb.asm.tree.InsnNode(Opcodes.RETURN))
      return mn
    }
    c.methods.add(m("entry", "helper"))
    c.methods.add(m("helper", "leaf"))
    c.methods.add(m("leaf", null))
    c.methods.add(m("island", null))
    return mapOf("C" to c)
  }

  @Test
  fun `closure follows transitive calls`() {
    val closure = classes().methodCallClosure(setOf(MethodRef("C", "entry", "()V")))
    assertEquals(setOf("entry", "helper", "leaf"), closure.map { it.name }.toSet())
  }

  @Test
  fun `a seed outside the map is dropped`() {
    val closure = classes().methodCallClosure(setOf(MethodRef("C", "missing", "()V")))
    assertEquals(emptySet<MethodRef>(), closure)
  }

  @Test
  fun `scope restricts which classes are walked`() {
    val closure = classes().methodCallClosure(setOf(MethodRef("C", "entry", "()V")), scope = { false })
    assertEquals(emptySet<MethodRef>(), closure)
  }
}
