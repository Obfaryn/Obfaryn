package com.peco2282.obfaryn.api.cfg

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TableSwitchInsnNode
import org.objectweb.asm.tree.TryCatchBlockNode

class ControlFlowGraphTest {

  private fun method(access: Int = Opcodes.ACC_PUBLIC, desc: String = "()V", build: InsnList.() -> Unit): MethodNode {
    val m = MethodNode(access, "m", desc, null, null)
    m.instructions.build()
    return m
  }

  private fun edgesByKind(block: BasicBlock, kind: EdgeKind) = block.successors.filter { it.kind == kind }

  @Test fun straightLineIsOneExitBlock() {
    val m = method {
      add(InsnNode(Opcodes.NOP))
      add(InsnNode(Opcodes.NOP))
      add(InsnNode(Opcodes.RETURN))
    }
    val cfg = ControlFlowGraph.of(m)
    assertEquals(1, cfg.blocks.size)
    val b = cfg.blocks.single()
    assertTrue(b.isEntry)
    assertTrue(b.isExit)
    assertTrue(b.isReachable)
    assertTrue(b.successors.isEmpty())
    assertTrue(cfg.unreachable.isEmpty())
    assertEquals(b, cfg.entry)
  }

  @Test fun trailingLabelAfterReturnIsNotUnreachable() {
    // Methods compiled with debug info end with a LabelNode after the final RETURN (it closes the
    // local-variable scopes). That trailing pseudo-only run carries no real instruction and has no
    // predecessor, so it must not be reported as dead code.
    val m = method {
      add(InsnNode(Opcodes.RETURN))
      add(LabelNode(Label()))
    }
    val cfg = ControlFlowGraph.of(m)
    assertTrue(cfg.unreachable.isEmpty(), "a trailing label after return is not dead code")
  }

  @Test fun ifElseHasConditionalAndFallThroughWithMergePredecessors() {
    val thenL = LabelNode(Label())
    val endL = LabelNode(Label())
    val m = method(desc = "(I)V") {
      add(org.objectweb.asm.tree.VarInsnNode(Opcodes.ILOAD, 0))
      add(JumpInsnNode(Opcodes.IFNE, thenL)) // block 0 tail
      // else branch (fall-through), block 1
      add(InsnNode(Opcodes.NOP))
      add(JumpInsnNode(Opcodes.GOTO, endL))
      // then branch, block 2
      add(thenL)
      add(InsnNode(Opcodes.NOP))
      // merge, block 3
      add(endL)
      add(InsnNode(Opcodes.RETURN))
    }
    val cfg = ControlFlowGraph.of(m)
    val entry = cfg.entry!!
    assertEquals(1, edgesByKind(entry, EdgeKind.CONDITIONAL).size)
    assertEquals(1, edgesByKind(entry, EdgeKind.FALL_THROUGH).size)
    // Merge block has two predecessors (goto from else, fall-through from then).
    val merge = cfg.blockContaining(m.instructions.last)!!
    assertEquals(2, merge.predecessors.size)
    assertTrue(cfg.unreachable.isEmpty())
  }

  @Test fun loopHasBackEdge() {
    val headL = LabelNode(Label())
    val m = method(desc = "(I)V") {
      add(headL)
      add(org.objectweb.asm.tree.VarInsnNode(Opcodes.ILOAD, 0))
      add(JumpInsnNode(Opcodes.IFNE, headL)) // conditional back edge to head
      add(InsnNode(Opcodes.RETURN))
    }
    val cfg = ControlFlowGraph.of(m)
    val head = cfg.entry!!
    // Some block has a CONDITIONAL edge back to the head block (a back edge).
    val backEdge = cfg.blocks.flatMap { it.successors }
      .firstOrNull { it.kind == EdgeKind.CONDITIONAL && it.to == head }
    assertNotNull(backEdge, "expected a back edge to the loop head")
    assertTrue(cfg.blocks.all { it.isReachable })
  }

  @Test fun lookupSwitchHasCasePlusDefaultEdgesAndKeepsDuplicateTargets() {
    val a = LabelNode(Label())
    val d = LabelNode(Label())
    val m = method(desc = "(I)V") {
      add(org.objectweb.asm.tree.VarInsnNode(Opcodes.ILOAD, 0))
      // two keys map to the SAME label a -> two distinct SWITCH edges must survive
      add(LookupSwitchInsnNode(d, intArrayOf(1, 2), arrayOf(a, a)))
      add(a)
      add(InsnNode(Opcodes.RETURN))
      add(d)
      add(InsnNode(Opcodes.RETURN))
    }
    val cfg = ControlFlowGraph.of(m)
    val sw = cfg.entry!!
    val switchEdges = edgesByKind(sw, EdgeKind.SWITCH)
    assertEquals(3, switchEdges.size, "2 cases (same target, kept) + default")
  }

  @Test fun tableSwitchEdges() {
    val c0 = LabelNode(Label())
    val c1 = LabelNode(Label())
    val d = LabelNode(Label())
    val m = method(desc = "(I)V") {
      add(org.objectweb.asm.tree.VarInsnNode(Opcodes.ILOAD, 0))
      add(TableSwitchInsnNode(0, 1, d, c0, c1))
      add(c0); add(InsnNode(Opcodes.RETURN))
      add(c1); add(InsnNode(Opcodes.RETURN))
      add(d); add(InsnNode(Opcodes.RETURN))
    }
    val cfg = ControlFlowGraph.of(m)
    assertEquals(3, edgesByKind(cfg.entry!!, EdgeKind.SWITCH).size)
  }

  @Test fun tryCatchProducesExceptionEdgeWithHandlerType() {
    val start = LabelNode(Label())
    val end = LabelNode(Label())
    val handler = LabelNode(Label())
    val m = method {
      add(start)
      add(InsnNode(Opcodes.NOP))
      add(end)
      add(InsnNode(Opcodes.RETURN))
      add(handler)
      add(InsnNode(Opcodes.POP))
      add(InsnNode(Opcodes.RETURN))
    }
    m.tryCatchBlocks.add(TryCatchBlockNode(start, end, handler, "java/lang/Exception"))
    val cfg = ControlFlowGraph.of(m)
    val exc = cfg.blocks.flatMap { it.successors }.filter { it.kind == EdgeKind.EXCEPTION }
    assertTrue(exc.isNotEmpty(), "expected an exception edge")
    assertTrue(exc.all { it.handlerType == "java/lang/Exception" })
    val handlerBlock = cfg.blockContaining(handler)!!
    assertTrue(exc.all { it.to == handlerBlock })
  }

  @Test fun finallyHandlerTypeIsNull() {
    val start = LabelNode(Label())
    val end = LabelNode(Label())
    val handler = LabelNode(Label())
    val m = method {
      add(start)
      add(InsnNode(Opcodes.NOP))
      add(end)
      add(InsnNode(Opcodes.RETURN))
      add(handler)
      add(InsnNode(Opcodes.ATHROW))
    }
    m.tryCatchBlocks.add(TryCatchBlockNode(start, end, handler, null))
    val cfg = ControlFlowGraph.of(m)
    val exc = cfg.blocks.flatMap { it.successors }.filter { it.kind == EdgeKind.EXCEPTION }
    assertTrue(exc.isNotEmpty())
    assertTrue(exc.all { it.handlerType == null })
  }

  @Test fun unreachableCodeAfterGotoIsDetected() {
    val tgt = LabelNode(Label())
    val m = method {
      add(JumpInsnNode(Opcodes.GOTO, tgt))
      // dead instruction between goto and its target
      add(InsnNode(Opcodes.NOP))
      add(tgt)
      add(InsnNode(Opcodes.RETURN))
    }
    val cfg = ControlFlowGraph.of(m)
    assertTrue(cfg.unreachable.isNotEmpty(), "dead NOP block should be unreachable")
    assertTrue(cfg.unreachable.none { it.isEntry })
    assertFalse(cfg.unreachable.any { it.isReachable })
  }

  @Test fun athrowAndReturnAreExitBlocksWithNoSuccessors() {
    val m = method {
      add(InsnNode(Opcodes.ACONST_NULL))
      add(InsnNode(Opcodes.ATHROW))
    }
    val cfg = ControlFlowGraph.of(m)
    val b = cfg.blocks.single()
    assertTrue(b.isExit)
    assertTrue(b.successors.isEmpty())
  }

  @Test fun emptyAndBodylessMethods() {
    val empty = ControlFlowGraph.of(MethodNode(Opcodes.ACC_PUBLIC, "m", "()V", null, null))
    assertTrue(empty.blocks.isEmpty())
    assertNull(empty.entry)
    val abstract = ControlFlowGraph.of(MethodNode(Opcodes.ACC_ABSTRACT, "m", "()V", null, null))
    assertTrue(abstract.blocks.isEmpty())
    assertNull(abstract.entry)
  }

  @Test fun jsrRetIsRefused() {
    val sub = LabelNode(Label())
    val m = method {
      add(JumpInsnNode(Opcodes.JSR, sub))
      add(InsnNode(Opcodes.RETURN))
      add(sub)
      add(org.objectweb.asm.tree.VarInsnNode(Opcodes.RET, 1))
    }
    assertNull(ControlFlowGraph.ofOrNull(m))
    try {
      ControlFlowGraph.of(m)
      throw AssertionError("expected IllegalArgumentException")
    } catch (e: IllegalArgumentException) {
      // expected
    }
  }

  @Test fun constructionDoesNotMutateMethodAndIsDeterministic() {
    val tgt = LabelNode(Label())
    fun fresh() = method(desc = "(I)V") {
      add(org.objectweb.asm.tree.VarInsnNode(Opcodes.ILOAD, 0))
      add(JumpInsnNode(Opcodes.IFEQ, tgt))
      add(LdcInsnNode("x"))
      add(InsnNode(Opcodes.POP))
      add(tgt)
      add(InsnNode(Opcodes.RETURN))
    }
    val m = fresh()
    val before: List<AbstractInsnNode> = m.instructions.toArray().toList()
    val g1 = ControlFlowGraph.of(m)
    val after: List<AbstractInsnNode> = m.instructions.toArray().toList()
    assertEquals(before, after, "of() must not mutate the instruction list")
    // Determinism: same structural shape (block count, edge kinds per block) on a rebuild.
    val g2 = ControlFlowGraph.of(m)
    assertEquals(g1.blocks.size, g2.blocks.size)
    assertEquals(
      g1.blocks.map { b -> b.successors.map { it.kind } },
      g2.blocks.map { b -> b.successors.map { it.kind } },
    )
  }

  @Test fun blockContainingForeignInsnIsNull() {
    val m = method { add(InsnNode(Opcodes.RETURN)) }
    val cfg = ControlFlowGraph.of(m)
    assertNull(cfg.blockContaining(InsnNode(Opcodes.NOP)))
  }
}
