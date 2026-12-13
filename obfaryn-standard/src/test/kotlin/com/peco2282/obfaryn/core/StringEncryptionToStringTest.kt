package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.transformer.StringEncryptionTransformer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*
import java.util.Random

/**
 * A Kotlin data class compiles its `toString()` to `StringConcatFactory.makeConcatWithConstants`
 * with the field names as recipe literals (e.g. `"Field(world="`). This pins that those literals
 * do not survive string encryption as plaintext — the gap HARDENING ⑤ flagged for data classes —
 * because the pass desugars the concat and encrypts the resulting constants in the same body.
 */
class StringEncryptionToStringTest {
  private val secret = "Field(world="

  private fun dataClassLikeToString(): ClassNode = ClassNode().apply {
    name = "app/Model"
    version = Opcodes.V9 // indified string concat requires a 9+ class file
    access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
    superName = "java/lang/Object"
    val bsm = Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/StringConcatFactory",
      "makeConcatWithConstants",
      "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
        "Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;", false)
    methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "render",
      "(Ljava/lang/String;)Ljava/lang/String;", null, null).apply {
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      instructions.add(InvokeDynamicInsnNode("makeConcatWithConstants",
        "(Ljava/lang/String;)Ljava/lang/String;", bsm, "$secret\u0001)"))
      instructions.add(InsnNode(Opcodes.ARETURN))
      maxStack = 1
      maxLocals = 1
    })
  }

  private fun load(classes: Collection<ClassNode>): ClassLoader {
    val names = classes.mapTo(hashSetOf()) { it.name }
    val bytecode = classes.associate { current ->
      val writer = object : ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS) {
        override fun getCommonSuperClass(type1: String, type2: String): String =
          if (type1 in names || type2 in names) "java/lang/Object"
          else runCatching { super.getCommonSuperClass(type1, type2) }.getOrDefault("java/lang/Object")
      }
      current.accept(writer)
      current.name.replace('/', '.') to writer.toByteArray()
    }
    return object : ClassLoader(javaClass.classLoader) {
      override fun findClass(name: String): Class<*> =
        bytecode[name]?.let { defineClass(name, it, 0, it.size) } ?: super.findClass(name)
    }
  }

  @Test fun `data class toString field-name literals are encrypted, not left as plaintext`() {
    val node = dataClassLikeToString()
    val context = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
    StringEncryptionTransformer(Random(7)).transform(context)

    // The recipe literal must not survive as a readable constant anywhere in the output.
    val everyConstant = context.classes.values.flatMap { owner ->
      owner.methods.flatMap { it.instructions.toArray().filterIsInstance<LdcInsnNode>() }
        .mapNotNull { it.cst as? String }
    }
    assertTrue(everyConstant.none { it.contains(secret) },
      "plaintext field-name literal survived string encryption: $everyConstant")
    // The concat was actually rewritten (no invokedynamic remains to carry the literal).
    assertTrue(node.methods.single { it.name == "render" }
      .instructions.toArray().none { it is InvokeDynamicInsnNode })

    // Behavior is preserved: the string is reconstructed at runtime.
    val loaded = load(context.classes.values).loadClass("app.Model")
    val result = loaded.getMethod("render", String::class.java).invoke(null, "earth")
    assertEquals("Field(world=earth)", result)
  }
}
