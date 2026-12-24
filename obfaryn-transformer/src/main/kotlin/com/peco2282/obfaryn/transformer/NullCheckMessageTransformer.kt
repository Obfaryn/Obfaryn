package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.Transformer
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.FrameNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.MethodInsnNode

/**
 * Blanks the human-readable name/message strings the Kotlin compiler bakes into
 * `kotlin.jvm.internal.Intrinsics` null checks and lateinit access errors.
 *
 * These literals (`checkNotNullParameter(x, "name")`, `throwUninitializedPropertyAccessException("name")`,
 * and the sibling checks) leak original parameter, expression and property names verbatim into the
 * class file, so they survive renaming and hand a decompiler the source identifiers for free. The
 * only observable change is the text of the exception thrown on a contract violation, which the
 * replacement empties to `""`; control flow, which method is called and every stack shape are
 * untouched, so no frame recomputation is required.
 *
 * Opt-in: enabled by [com.peco2282.obfaryn.core.ObfuscationConfig.stripParameterNames]. Code that
 * reflects on these messages (rare) should keep the carrying classes.
 */
class NullCheckMessageTransformer : Transformer {
  override val id: String = "null-check-message-strip"
  // Must run before virtualization (order 5): once a method is compiled into a VM program the
  // Intrinsics null-check call and its name LDC are gone from method.instructions, so a later strip
  // is a silent no-op and the leaked Kotlin parameter/property names survive in the VM data.
  override val order: Int = 3

  var count = 0
    private set

  override fun transform(context: ObfuscationContext) {
    count = 0
    for (owner in context.classes.values) {
      for (method in owner.methods) {
        if (!context.transformationPolicy.canTransformBody(owner, method)) continue
        var insn: AbstractInsnNode? = method.instructions.first
        while (insn != null) {
          if (insn is MethodInsnNode && insn.opcode == Opcodes.INVOKESTATIC &&
            insn.owner == INTRINSICS && insn.name in TARGETS) {
            val message = precedingConstant(insn)
            if (message != null && (message.cst as String).isNotEmpty()) {
              message.cst = ""
              count++
            }
          }
          insn = insn.next
        }
      }
    }
  }

  /**
   * The trailing `String` argument of a targeted call is pushed by the constant [LdcInsnNode]
   * immediately before it; skip only the pseudo-nodes that carry no stack effect.
   */
  private fun precedingConstant(call: MethodInsnNode): LdcInsnNode? {
    var prev: AbstractInsnNode? = call.previous
    while (prev is LabelNode || prev is LineNumberNode || prev is FrameNode) prev = prev.previous
    return (prev as? LdcInsnNode)?.takeIf { it.cst is String }
  }

  private companion object {
    const val INTRINSICS = "kotlin/jvm/internal/Intrinsics"

    /**
     * Intrinsics whose last `String` argument is a source identifier or a message describing one.
     * Each takes that string as its final parameter, so the constant feeding it sits directly
     * before the call. The two-message `checkReturnedValueIsNotNull` overload loses only its
     * trailing message here, which is enough to drop the leaked name.
     */
    val TARGETS = setOf(
      "checkNotNullParameter",
      "checkParameterIsNotNull",
      "checkNotNullExpressionValue",
      "checkExpressionValueIsNotNull",
      "checkReturnedValueIsNotNull",
      "checkFieldIsNotNull",
      "throwUninitializedPropertyAccessException",
    )
  }
}
