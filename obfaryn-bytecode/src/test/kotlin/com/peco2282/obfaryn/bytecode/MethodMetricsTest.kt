package com.peco2282.obfaryn.bytecode

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.MethodNode

class MethodMetricsTest {
  private fun method(build: MethodNode.() -> Unit): MethodNode {
    val m = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "m", "()V", null, null)
    m.build()
    return m
  }

  @Test
  fun `counts real instructions and ignores labels`() {
    val m = method {
      visitLabel(Label())          // pseudo-node, not counted
      visitInsn(Opcodes.ICONST_0)  // 1
      visitInsn(Opcodes.POP)       // 2
      visitInsn(Opcodes.RETURN)    // 3
    }
    assertEquals(3, m.realInstructionCount())
    assertEquals(0, m.branchCount())
  }

  @Test
  fun `counts branch points`() {
    val target = Label()
    val m = method {
      visitInsn(Opcodes.ICONST_1)
      visitJumpInsn(Opcodes.IFEQ, target)   // branch 1
      visitLabel(target)
      visitInsn(Opcodes.RETURN)
    }
    assertEquals(1, m.branchCount())
  }

  @Test
  fun `of computes all three and byte size is positive`() {
    val m = method {
      visitInsn(Opcodes.ICONST_0)
      visitInsn(Opcodes.POP)
      visitInsn(Opcodes.RETURN)
    }
    val metrics = MethodMetrics.of(m)
    assertEquals(3, metrics.instructions)
    assertEquals(0, metrics.branches)
    assertTrue(metrics.bytes > 0, "byte size should be positive")
  }
}
