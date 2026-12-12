package com.peco2282.obfaryn.bytecode.asm

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodNode

class InstructionEditorTest {
  private fun method(vararg opcodes: Int) = MethodNode(Opcodes.ACC_PUBLIC, "m", "()V", null, null).apply {
    for (opcode in opcodes) instructions.add(InsnNode(opcode))
  }

  private fun opcodes(method: MethodNode) = method.instructions.toArray().map { it.opcode }

  @Test fun snapshotLetsAReplacingLoopSeeEachOriginalOnce() {
    val method = method(Opcodes.ICONST_0, Opcodes.ICONST_1, Opcodes.ICONST_2)
    var visited = 0
    for (insn in InstructionEditor.snapshot(method)) {
      visited++
      // Replace every ICONST_* with two instructions; a live iteration would revisit the inserts.
      InstructionEditor.replace(method, insn, InsnList().apply { add(InsnNode(Opcodes.NOP)); add(InsnNode(Opcodes.POP)) })
    }
    assertEquals(3, visited)
    assertEquals(List(3) { listOf(Opcodes.NOP, Opcodes.POP) }.flatten(), opcodes(method))
  }

  @Test fun replaceWithSingleNodeAndRemovePreserveOrder() {
    val method = method(Opcodes.ICONST_0, Opcodes.ICONST_1, Opcodes.ICONST_2)
    val middle = method.instructions.toArray()[1]
    InstructionEditor.replace(method, middle, InsnNode(Opcodes.NOP))
    assertEquals(listOf(Opcodes.ICONST_0, Opcodes.NOP, Opcodes.ICONST_2), opcodes(method))
    InstructionEditor.remove(method, method.instructions.toArray()[1])
    assertEquals(listOf(Opcodes.ICONST_0, Opcodes.ICONST_2), opcodes(method))
  }

  @Test fun prependInsertsBeforeTheFirstInstruction() {
    val method = method(Opcodes.RETURN)
    InstructionEditor.prepend(method, InsnList().apply { add(LdcInsnNode("x")); add(InsnNode(Opcodes.POP)) })
    assertEquals(listOf(Opcodes.LDC, Opcodes.POP, Opcodes.RETURN), opcodes(method))
  }

  @Test fun replaceWithBuiltMethodCarriesTheHandlerTable() {
    val method = method(Opcodes.ICONST_0, Opcodes.RETURN)
    val target = method.instructions.toArray()[0]
    // A built body that uses tryCatch: its handler table lives on the MethodNode, not the InsnList.
    val built = buildMethod {
      tryCatch({ it.insn(Opcodes.NOP) }, "java/lang/Exception") { it.insn(Opcodes.POP) }
    }
    InstructionEditor.replace(method, target, built)
    assertFalse(opcodes(method).contains(Opcodes.ICONST_0), "target was removed")
    assertEquals(1, method.tryCatchBlocks.size, "the handler table rode along with the instructions")
    // The built body applies once: a second use must be rejected.
    assertThrows(IllegalStateException::class.java) { built.applyTo(method) }
  }
}
