/*
 * Bytecode · method verification.
 *
 * Standard-free, classpath-free data-flow verification of a single method, for use as a
 * post-transform gate: a pass can check that what it just generated is valid JVM bytecode before it
 * reaches the writer or the consumer's JVM. Uses ASM's hierarchy-agnostic `BasicVerifier`, so it
 * needs no classpath and never falsely rejects an application reference type.
 */
package com.peco2282.obfaryn.bytecode

import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.BasicVerifier

object BytecodeVerifier {
  /**
   * Whether [method] can be meaningfully data-flow verified by [verify]. False for an abstract or
   * native method (no body), an empty body, or a method using the deprecated `jsr`/`ret` subroutine
   * instructions, which the analyzer does not model.
   */
  fun isVerifiable(method: MethodNode): Boolean =
    method.instructions.size() > 0 &&
      method.access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) == 0 &&
      method.instructions.toArray().none { it.opcode == Opcodes.JSR || it.opcode == Opcodes.RET }

  /**
   * Data-flow-verifies [method] (declared in the class named [ownerInternalName], e.g.
   * `com/example/Foo`). Returns `null` when the method verifies, or the throwable describing the
   * first problem (stack imbalance, bad operand, illegal instruction sequence).
   *
   * Side effect: this recomputes and **overwrites** `method.maxStack` and `method.maxLocals` (via
   * ASM's `analyzeAndComputeMaxs`), so an understated frame size is corrected in place rather than
   * reported as a failure. It mutates only those two fields; the instruction list is not changed.
   * Verification uses `BasicVerifier`, which is hierarchy-agnostic: it needs no classpath and never
   * rejects a method merely because a referenced application type is unknown.
   *
   * The caller should gate on [isVerifiable] first; verifying an ineligible method is undefined.
   */
  fun verify(ownerInternalName: String, method: MethodNode): Throwable? {
    // analyzeAndComputeMaxs sets maxLocals, then maxStack = -1, runs the analysis, and only writes
    // the real maxStack afterwards. If the analysis throws, the method is left with maxStack = -1
    // (and a possibly-wrong maxLocals), which corrupts a later COMPUTE_MAXS-free write. Restore the
    // original frame sizes on failure so a caller that rolls back only the instruction list is not
    // left with a broken method.
    val savedMaxStack = method.maxStack
    val savedMaxLocals = method.maxLocals
    val failure = runCatching {
      Analyzer(BasicVerifier()).analyzeAndComputeMaxs(ownerInternalName, method)
    }.exceptionOrNull()
    if (failure != null) {
      method.maxStack = savedMaxStack
      method.maxLocals = savedMaxLocals
    }
    return failure
  }

  /** Convenience boolean form of [verify]: true when [method] verifies. */
  fun verifies(ownerInternalName: String, method: MethodNode): Boolean =
    verify(ownerInternalName, method) == null
}
