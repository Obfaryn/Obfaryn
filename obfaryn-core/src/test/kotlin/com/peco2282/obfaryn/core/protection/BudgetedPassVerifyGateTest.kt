package com.peco2282.obfaryn.core.protection

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.core.context.ObfuscationContext as CoreContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.MethodNode

/**
 * The post-transform verification gate in [BudgetedPass]: a body pass that produces data-flow-
 * invalid bytecode must have that class rolled back (not emitted), with a `verify:invalid-bytecode`
 * reason, instead of the bad bytecode reaching the final writer or the consumer's JVM.
 */
class BudgetedPassVerifyGateTest {
  private val feature = BodyFeature("test:gate")

  private fun targetClass() = ClassNode().apply {
    version = Opcodes.V1_8; access = Opcodes.ACC_PUBLIC; name = "app/Target"; superName = "java/lang/Object"
    methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "f", "()I", null, null).apply {
      instructions.add(InsnNode(Opcodes.ICONST_1))
      instructions.add(InsnNode(Opcodes.IRETURN))
      maxStack = 1
    })
  }

  private fun opcodes(node: ClassNode) =
    node.methods.first { it.name == "f" }.instructions.toArray().filter { it.opcode >= 0 }.map { it.opcode }

  @Test fun `a pass that emits invalid bytecode is rolled back by the verification gate`() {
    val target = targetClass()
    val context = CoreContext(linkedMapOf(target.name to target), linkedMapOf())
    // A pass that corrupts f by prepending POP on an empty stack (operand-stack underflow).
    val corrupting = object : Transformer {
      override val id = "corrupting"
      override val isolatedBodyFeature = feature
      override val transformedCount get() = 1
      override fun transform(ctx: ObfuscationContext) {
        val f = ctx.classes.values.first().methods.first { it.name == "f" }
        f.instructions.insertBefore(f.instructions.first, InsnNode(Opcodes.POP))
      }
    }
    val pass = BudgetedPass(corrupting, feature, emptyMap(), detailed = true) { 1 }
    pass.transform(context)

    // The class is rolled back: f still returns the constant, with no injected POP.
    assertEquals(listOf(Opcodes.ICONST_1, Opcodes.IRETURN), opcodes(context.findClass("app/Target")!!))
    val report = pass.report()
    assertEquals(1L, report.metrics["budgetRejectedClasses"])
    assertTrue(report.methods.any { it.reason.startsWith("class-rollback:verify:invalid-bytecode") }) {
      "expected a verify rollback row, got ${report.methods.map { it.reason }}"
    }
  }

  @Test fun `a valid pass still applies (gate does not reject correct bytecode)`() {
    val target = targetClass()
    val context = CoreContext(linkedMapOf(target.name to target), linkedMapOf())
    // A pass that rewrites f to `return 2` with a correct stack.
    val valid = object : Transformer {
      override val id = "valid"
      override val isolatedBodyFeature = feature
      override val transformedCount get() = 1
      override fun transform(ctx: ObfuscationContext) {
        val f = ctx.classes.values.first().methods.first { it.name == "f" }
        f.instructions.clear()
        f.instructions.add(InsnNode(Opcodes.ICONST_2))
        f.instructions.add(InsnNode(Opcodes.IRETURN))
      }
    }
    val pass = BudgetedPass(valid, feature, emptyMap(), detailed = true) { 1 }
    pass.transform(context)
    assertEquals(listOf(Opcodes.ICONST_2, Opcodes.IRETURN), opcodes(context.findClass("app/Target")!!))
    assertEquals(0L, pass.report().metrics["budgetRejectedClasses"])
  }
}
