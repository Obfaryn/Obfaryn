package com.peco2282.obfaryn.transformer.arithmetic

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.api.transformer.*
import com.peco2282.obfaryn.bytecode.asm.buildMethod
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.tree.*
import java.util.Random

/**
 * Keyed JVM int/long identities for `+`, `-` and `^`, plus shift-count diversification for the six
 * shift opcodes. Never changes floating point, multiplication, division, remainder or evaluation
 * order, and never duplicates an operand (so side effects stay ordered and run-once).
 */
class IntegerArithmeticTransformer @JvmOverloads constructor(
  private val random: Random,
  private val maxOperationsPerMethod: Int = 16,
) : Transformer {
  init { require(maxOperationsPerMethod >= 0) }
  override val isolatedBodyFeature = BodyFeature.INTEGER_ARITHMETIC
  override val transformedCount: Int get() = count
  override val id = StandardPassIds.INTEGER_ARITHMETIC
  override val order = 32
  override val requiresFrameRecomputation = true
  var count = 0
    private set
  override fun report() = TransformerReport(id, mapOf("transformed" to count.toLong()))

  override fun skipReason(context: ObfuscationContext, owner: ClassNode,
    method: MethodNode): String = when {
    !context.transformationInputs.isApplicationClass(owner.name) -> "outside-application-scope"
    maxOperationsPerMethod == 0 -> "arithmetic-operation-budget-zero"
    method.name.startsWith('<') -> "constructor-or-class-initializer"
    method.access and (ACC_ABSTRACT or ACC_NATIVE or ACC_SYNTHETIC) != 0 -> "no-supported-bytecode-body"
    else -> "no-supported-integer-operations"
  }

  override fun transform(context: ObfuscationContext) {
    count = 0
    context.forEachTransformableMethod(BodyFeature.INTEGER_ARITHMETIC) { owner, method ->
      if (!context.transformationInputs.isApplicationClass(owner.name)) return@forEachTransformableMethod
      if (method.name.startsWith('<') || method.access and (ACC_ABSTRACT or ACC_NATIVE or ACC_SYNTHETIC) != 0)
        return@forEachTransformableMethod
      var operations = 0
      // Snapshot prevents recursive expansion of our own generated arithmetic.
      for (instruction in method.instructions.toArray()) {
        if (operations >= maxOperationsPerMethod) break
        val opcode = instruction.opcode
        // Only the top operand is transformed, so side effects and operand evaluation stay ordered.
        val code = when (opcode) {
          IADD, ISUB, IXOR, LADD, LSUB, LXOR -> {
            val wide = opcode == LADD || opcode == LSUB || opcode == LXOR
            val key = if (wide) random.nextLong() else random.nextInt().toLong()
            buildMethod {
              val constant: (Long) -> Unit = { ldc(if (wide) it else it.toInt()) }
              when (opcode) {
                IADD, LADD -> { // a + b == (a + (b + k)) - k, with JVM modular overflow.
                  constant(key); insn(if (wide) LADD else IADD)
                  insn(opcode); constant(key); insn(if (wide) LSUB else ISUB)
                }
                ISUB, LSUB -> { // a - b == (a - (b + k)) + k.
                  constant(key); insn(if (wide) LADD else IADD)
                  insn(opcode); constant(key); insn(if (wide) LADD else IADD)
                }
                else -> { // a xor b == (a xor (b xor k)) xor k.
                  constant(key); insn(opcode)
                  insn(opcode); constant(key); insn(opcode)
                }
              }
            }.instructions()
          }
          ISHL, ISHR, IUSHR, LSHL, LSHR, LUSHR -> {
            // The shift count is an int top operand that the JVM masks to the low bits of the shifted
            // width (`& 0x1f` for int shifts, `& 0x3f` for long shifts). Adding a multiple of that
            // width leaves the masked count — and therefore the result — unchanged. The multiplier is
            // kept small and positive so `width * k` neither overflows int nor lands on zero (which
            // would be a no-op rewrite). Only the count is touched; the shifted value is left alone.
            val width = if (opcode == LSHL || opcode == LSHR || opcode == LUSHR) 64 else 32
            val delta = width * (random.nextInt(0x3FFFFF) + 1)
            buildMethod { ldc(delta); insn(IADD); insn(opcode) }.instructions()
          }
          else -> continue
        }
        method.instructions.insertBefore(instruction, code)
        method.instructions.remove(instruction)
        operations++
        count++
      }
    }
  }
}
