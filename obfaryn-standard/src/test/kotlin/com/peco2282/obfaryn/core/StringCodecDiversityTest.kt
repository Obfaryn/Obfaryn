package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.transformer.RollingStringEncryptionCodec
import com.peco2282.obfaryn.transformer.StringEncryptionTransformer
import com.peco2282.obfaryn.transformer.XorStringEncryptionCodec
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*
import java.util.Random

/**
 * Baseline codec diversity: with a codec pool, each class draws its own string codec, so one
 * reimplemented decoder does not cover the whole archive. The round-trip must still hold for every
 * class regardless of which codec it drew, and the default (no pool) must keep using one codec.
 */
class StringCodecDiversityTest {
  private val decoderDesc = "(Ljava/lang/String;I)Ljava/lang/String;"

  private fun classWithSecret(index: Int): ClassNode = ClassNode().apply {
    name = "app/C$index"
    version = Opcodes.V1_8
    access = Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER
    superName = "java/lang/Object"
    methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "get", "()Ljava/lang/String;", null, null).apply {
      instructions.add(LdcInsnNode("secret-$index"))
      instructions.add(InsnNode(Opcodes.ARETURN))
      maxStack = 1
      maxLocals = 0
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

  /** Opcode sequence of a class's generated decryptor, identifying which codec it used. */
  private fun decoderFingerprint(owner: ClassNode): List<Int>? =
    owner.methods.firstOrNull { it.desc == decoderDesc }
      ?.instructions?.toArray()?.map { it.opcode }?.filter { it >= 0 }

  private fun appClasses(ctx: ObfuscationContext) =
    ctx.classes.values.filter { it.name.startsWith("app/") }

  @Test fun `pooled codecs vary per class and every class still round-trips`() {
    val nodes = (0 until 16).map { classWithSecret(it) }
    val ctx = ObfuscationContext(LinkedHashMap(nodes.associateBy { it.name }), linkedMapOf())
    val pool = listOf(RollingStringEncryptionCodec(), XorStringEncryptionCodec())
    StringEncryptionTransformer(Random(1)).also { it.codecPool = pool }.transform(ctx)

    // No plaintext secret survives as a readable constant.
    val constants = ctx.classes.values.flatMap { owner ->
      owner.methods.flatMap { it.instructions.toArray().filterIsInstance<LdcInsnNode>() }.mapNotNull { it.cst as? String }
    }
    assertTrue(constants.none { it.startsWith("secret-") }, "plaintext secret survived: $constants")

    // Diversity: at least two distinct decoder shapes appear across the archive.
    val fingerprints = appClasses(ctx).mapNotNull { decoderFingerprint(it) }.toSet()
    assertTrue(fingerprints.size >= 2, "expected >=2 distinct codecs across classes, got ${fingerprints.size}")

    // Correctness: every class decodes to its original string, whichever codec it drew.
    val loader = load(ctx.classes.values)
    for (index in nodes.indices)
      assertEquals("secret-$index", loader.loadClass("app.C$index").getMethod("get").invoke(null))
  }

  @Test fun `default (no pool) uses one codec for the whole archive`() {
    val nodes = (0 until 16).map { classWithSecret(it) }
    val ctx = ObfuscationContext(LinkedHashMap(nodes.associateBy { it.name }), linkedMapOf())
    StringEncryptionTransformer(Random(1)).transform(ctx)

    val fingerprints = appClasses(ctx).mapNotNull { decoderFingerprint(it) }.toSet()
    assertEquals(1, fingerprints.size, "single-codec build must emit one decoder shape")

    val loader = load(ctx.classes.values)
    for (index in nodes.indices)
      assertEquals("secret-$index", loader.loadClass("app.C$index").getMethod("get").invoke(null))
  }
}
