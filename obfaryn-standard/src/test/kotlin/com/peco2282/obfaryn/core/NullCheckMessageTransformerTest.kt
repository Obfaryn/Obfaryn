package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.transformer.NullCheckMessageTransformer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*

class NullCheckMessageTransformerTest {
  private fun classOf(vararg methods: MethodNode) = ClassNode().apply {
    name = "app/Checks"
    version = Opcodes.V1_8
    access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
    superName = "java/lang/Object"
    this.methods.addAll(methods)
  }

  private fun ldcStrings(method: MethodNode) =
    method.instructions.toArray().filterIsInstance<LdcInsnNode>().mapNotNull { it.cst as? String }

  private fun run(node: ClassNode): NullCheckMessageTransformer {
    val transformer = NullCheckMessageTransformer()
    transformer.transform(ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf()))
    return transformer
  }

  @Test fun `blanks the parameter name of checkNotNullParameter`() {
    val method = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "greet", "(Ljava/lang/String;)V", null, null).apply {
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      instructions.add(LdcInsnNode("name"))
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "kotlin/jvm/internal/Intrinsics",
        "checkNotNullParameter", "(Ljava/lang/Object;Ljava/lang/String;)V", false))
      instructions.add(InsnNode(Opcodes.RETURN))
    }
    val node = classOf(method)
    val transformer = run(node)
    assertEquals(1, transformer.count)
    assertEquals(listOf(""), ldcStrings(method))
  }

  @Test fun `blanks the property name of a lateinit access error`() {
    val method = MethodNode(Opcodes.ACC_PUBLIC, "use", "()V", null, null).apply {
      instructions.add(LdcInsnNode("session"))
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "kotlin/jvm/internal/Intrinsics",
        "throwUninitializedPropertyAccessException", "(Ljava/lang/String;)V", false))
      instructions.add(InsnNode(Opcodes.RETURN))
    }
    val node = classOf(method)
    val transformer = run(node)
    assertEquals(1, transformer.count)
    assertEquals(listOf(""), ldcStrings(method))
  }

  @Test fun `tolerates line and label pseudo-nodes between the constant and the call`() {
    val method = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "check", "(Ljava/lang/Object;)V", null, null).apply {
      val label = LabelNode()
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      instructions.add(LdcInsnNode("value"))
      instructions.add(label)
      instructions.add(LineNumberNode(7, label))
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "kotlin/jvm/internal/Intrinsics",
        "checkNotNullExpressionValue", "(Ljava/lang/Object;Ljava/lang/String;)V", false))
      instructions.add(InsnNode(Opcodes.RETURN))
    }
    val node = classOf(method)
    assertEquals(1, run(node).count)
    assertEquals(listOf(""), ldcStrings(method))
  }

  @Test fun `leaves unrelated calls and non-constant arguments untouched`() {
    val method = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "mixed", "(Ljava/lang/String;)V", null, null).apply {
      // A constant that is not the message of a targeted Intrinsics call.
      instructions.add(LdcInsnNode("keep-me"))
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System", "load", "(Ljava/lang/String;)V", false))
      // Targeted call whose string argument is computed, not a constant: nothing to blank.
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "kotlin/jvm/internal/Intrinsics",
        "checkNotNullParameter", "(Ljava/lang/Object;Ljava/lang/String;)V", false))
      instructions.add(InsnNode(Opcodes.RETURN))
    }
    val node = classOf(method)
    val transformer = run(node)
    assertEquals(0, transformer.count)
    assertEquals(listOf("keep-me"), ldcStrings(method))
  }

  @Test fun `respects body transformation policy`() {
    val method = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "greet", "(Ljava/lang/String;)V", null, null).apply {
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      instructions.add(LdcInsnNode("name"))
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "kotlin/jvm/internal/Intrinsics",
        "checkNotNullParameter", "(Ljava/lang/Object;Ljava/lang/String;)V", false))
      instructions.add(InsnNode(Opcodes.RETURN))
    }
    val node = classOf(method)
    val context = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
    context.transformationPolicy = com.peco2282.obfaryn.api.transformer.TransformationPolicy { _, _ -> false }
    NullCheckMessageTransformer().transform(context)
    assertEquals(listOf("name"), ldcStrings(method))
  }

  private fun intrinsic(name: String, desc: String, vararg constants: String) =
    MethodNode(Opcodes.ACC_STATIC, "check", "(Ljava/lang/Object;)V", null, null).apply {
      if (desc.startsWith("(Ljava/lang/Object;")) instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      constants.forEach { instructions.add(LdcInsnNode(it)) }
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "kotlin/jvm/internal/Intrinsics", name, desc, false))
      instructions.add(InsnNode(Opcodes.RETURN))
    }

  @Test fun `blanks cast and legacy messages including both names of a two string check`() {
    val string = "Ljava/lang/String;"
    val methods = arrayOf(
      intrinsic("checkNotNull", "(Ljava/lang/Object;$string)V", "null cannot be cast to non-null type app.User"),
      intrinsic("throwNpe", "($string)V", "app.User"),
      intrinsic("checkFieldIsNotNull", "(Ljava/lang/Object;$string$string)V", "app.User", "name"))
    assertEquals(4, run(classOf(*methods)).count)
    assertEquals(listOf("", "", "", ""), methods.flatMap(::ldcStrings))
  }

  @Test fun `leaves the constant checked by an overload without a message`() {
    val method = MethodNode(Opcodes.ACC_STATIC, "check", "()V", null, null).apply {
      instructions.add(LdcInsnNode("value"))
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, "kotlin/jvm/internal/Intrinsics",
        "checkNotNull", "(Ljava/lang/Object;)V", false))
      instructions.add(InsnNode(Opcodes.RETURN))
    }
    assertEquals(0, run(classOf(method)).count)
    assertEquals(listOf("value"), ldcStrings(method))
  }
}
