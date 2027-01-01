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

  // Sub extends Base implements I; `helper()V` is declared in Base and as a default in I. A call keyed
  // on the static receiver Sub must resolve to Base.helper (a superclass method wins over an interface
  // default, JVM resolution), so the superclass chain is searched before interfaces.
  private fun superVsInterface(): Map<String, ClassNode> {
    fun ret(name: String, owner: String): MethodNode {
      val mn = MethodNode(Opcodes.ACC_PUBLIC, name, "()V", null, null)
      mn.instructions.add(org.objectweb.asm.tree.InsnNode(Opcodes.RETURN))
      return mn
    }
    val base = ClassNode().apply { name = "Base"; superName = "java/lang/Object"; methods.add(ret("helper", "Base")) }
    val iface = ClassNode().apply {
      name = "I"; superName = "java/lang/Object"; access = Opcodes.ACC_INTERFACE; methods.add(ret("helper", "I"))
    }
    val sub = ClassNode().apply {
      name = "Sub"; superName = "Base"; interfaces = listOf("I")
      val entry = MethodNode(Opcodes.ACC_PUBLIC, "entry", "()V", null, null)
      entry.instructions.add(org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, 0))
      entry.instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "Sub", "helper", "()V", false))
      entry.instructions.add(org.objectweb.asm.tree.InsnNode(Opcodes.RETURN))
      methods.add(entry)
    }
    return mapOf("Base" to base, "I" to iface, "Sub" to sub)
  }

  @Test
  fun `resolution searches the superclass chain before interface defaults`() {
    val closure = superVsInterface().methodCallClosure(setOf(MethodRef("Sub", "entry", "()V")))
    assertEquals(true, MethodRef("Base", "helper", "()V") in closure) { "Base.helper must be in the closure" }
    assertEquals(false, MethodRef("I", "helper", "()V") in closure) { "I.helper (the interface default) must not win over Base.helper" }
  }
}
