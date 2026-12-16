package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.transformer.DataClassToStringTransformer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*

class DataClassToStringTransformerTest {
  private val concatBsm = Handle(
    Opcodes.H_INVOKESTATIC, "java/lang/invoke/StringConcatFactory", "makeConcatWithConstants",
    "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
      "Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;",
    false,
  )

  private fun toStringMethod(recipe: String, desc: String = "(DDD)Ljava/lang/String;") =
    MethodNode(Opcodes.ACC_PUBLIC, "toString", "()Ljava/lang/String;", null, null).apply {
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      instructions.add(InvokeDynamicInsnNode("makeConcatWithConstants", desc, concatBsm, recipe))
      instructions.add(InsnNode(Opcodes.ARETURN))
    }

  private fun dataClass(toString: MethodNode, withComponent1: Boolean = true) = ClassNode().apply {
    name = "app/Foo"
    version = Opcodes.V11
    access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
    superName = "java/lang/Object"
    if (withComponent1) methods.add(MethodNode(Opcodes.ACC_PUBLIC, "component1", "()D", null, null))
    methods.add(toString)
  }

  private fun recipeOf(method: MethodNode): String =
    method.instructions.toArray().filterIsInstance<InvokeDynamicInsnNode>().single().bsmArgs[0] as String

  private fun run(node: ClassNode): DataClassToStringTransformer {
    val transformer = DataClassToStringTransformer()
    transformer.transform(ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf()))
    return transformer
  }

  @Test fun `strips class and field labels but keeps one marker per field`() {
    val toString = toStringMethod("Foo(velocityMultiplier=\u0001, curveIntensity=\u0001, gravityMultiplier=\u0001)")
    val node = dataClass(toString)
    assertEquals(1, run(node).count)
    assertEquals("\u0001\u0001\u0001", recipeOf(toString))
  }

  @Test fun `preserves TAG_CONST markers and their order`() {
    val toString = toStringMethod("Foo(a=\u0001\u0002b=\u0001)")
    val node = dataClass(toString)
    assertEquals(1, run(node).count)
    assertEquals("\u0001\u0002\u0001", recipeOf(toString))
  }

  @Test fun `leaves a non data class untouched`() {
    val toString = toStringMethod("Foo(a=\u0001)")
    val node = dataClass(toString, withComponent1 = false)
    assertEquals(0, run(node).count)
    assertEquals("Foo(a=\u0001)", recipeOf(toString))
  }

  @Test fun `leaves a hand written template without the generated shape intact`() {
    // A custom toString like `return "Player $name"` compiles to a recipe with no `=\u0001`.
    val toString = toStringMethod("Player \u0001", desc = "(Ljava/lang/String;)Ljava/lang/String;")
    val node = dataClass(toString)
    assertEquals(0, run(node).count)
    assertEquals("Player \u0001", recipeOf(toString))
  }

  @Test fun `respects body transformation policy`() {
    val toString = toStringMethod("Foo(a=\u0001)")
    val node = dataClass(toString)
    val context = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
    context.transformationPolicy = com.peco2282.obfaryn.api.transformer.TransformationPolicy { _, _ -> false }
    DataClassToStringTransformer().transform(context)
    assertEquals("Foo(a=\u0001)", recipeOf(toString))
  }
}
