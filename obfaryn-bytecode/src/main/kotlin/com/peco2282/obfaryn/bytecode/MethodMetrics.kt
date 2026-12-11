/*
 * Bytecode · method size metrics.
 *
 * Standard-free, purely structural measurements of a `MethodNode`: how many real instructions it
 * holds, how many branch points it has, and how large its code attribute would be in bytes. These
 * are the inputs a budgeting or size-gate pass needs; computing them here keeps the one authoritative
 * definition free of any policy or host type.
 */
package com.peco2282.obfaryn.bytecode

import org.objectweb.asm.commons.CodeSizeEvaluator
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TableSwitchInsnNode

/**
 * Structural size of a method: [instructions] real opcodes, [branches] branch points, and the
 * [bytes] the code attribute would occupy. All three are computed from the `MethodNode` alone with
 * no dependency on any host, policy or classpath.
 *
 * @property instructions number of real instructions (see [realInstructionCount]).
 * @property branches number of branch points: jumps and switches (see [branchCount]).
 * @property bytes estimated size in bytes of the method's code attribute (see [byteSize]).
 */
data class MethodMetrics(val instructions: Int, val branches: Int, val bytes: Int) {
  companion object {
    /** Measures [method] once, computing all three metrics. */
    fun of(method: MethodNode): MethodMetrics =
      MethodMetrics(method.realInstructionCount(), method.branchCount(), method.byteSize())
  }
}

/**
 * Number of real instructions (pseudo-nodes such as labels, line numbers and frames, which have a
 * negative opcode, are not counted).
 */
fun MethodNode.realInstructionCount(): Int = instructions.count { it.opcode >= 0 }

/** Number of branch points: conditional/unconditional jumps and `tableswitch`/`lookupswitch`. */
fun MethodNode.branchCount(): Int = instructions.count {
  it is JumpInsnNode || it is TableSwitchInsnNode || it is LookupSwitchInsnNode
}

/**
 * Estimated **upper bound**, in bytes, on the method's code attribute, from ASM's
 * `CodeSizeEvaluator`. Some instructions assemble to a variable width (e.g. jumps that may widen, or
 * `ldc` vs `ldc_w`), so this reports the largest they could take; the actual emitted size may be
 * smaller. Use it for budgeting against the 64 KiB method limit, not as an exact size.
 */
fun MethodNode.byteSize(): Int {
  val evaluator = CodeSizeEvaluator(null)
  accept(evaluator)
  return evaluator.maxSize
}
