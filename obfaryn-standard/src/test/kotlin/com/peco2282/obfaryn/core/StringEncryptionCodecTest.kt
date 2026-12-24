package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.transformer.StringEncryptionCodec
import com.peco2282.obfaryn.api.transformer.StringEncryptionResult
import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.transformer.StringEncryptionTransformer
import com.peco2282.obfaryn.transformer.builder.transformers
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*
import java.util.Random

class StringEncryptionCodecTest {
  private fun owner(inInterface: Boolean = false) = ClassNode().apply {
    name = "app/Strings"
    version = Opcodes.V1_8
    access = Opcodes.ACC_PUBLIC or if (inInterface) Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT else Opcodes.ACC_SUPER
    superName = "java/lang/Object"
    listOf("", "hello", "日本語\u0000🔐").forEachIndexed { index, value ->
      methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "text$index", "()Ljava/lang/String;", null, null).apply {
        instructions.add(LdcInsnNode(value))
        instructions.add(InsnNode(Opcodes.ARETURN))
        maxStack = 1
      })
    }
  }

  private fun loadOutput(node: ClassNode, classes: Collection<ClassNode> = listOf(node)): Class<*> {
    // Mirror the real output path: string encryption declares requiresFrameRecomputation, so the
    // JarWriter writes with COMPUTE_FRAMES. That lets a pluggable codec (e.g. the InstructionBuilder-
    // based XOR decryptor loop) omit hand-written stack-map frames. getCommonSuperClass falls back to
    // Object for the in-memory classes under test so frame computation never calls Class.forName on them.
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
      override fun findClass(name: String): Class<*> = bytecode[name]?.let {
        defineClass(name, it, 0, it.size)
      } ?: super.findClass(name)
    }.loadClass(node.name.replace('/', '.'))
  }

  private fun assertRuntime(node: ClassNode, classes: Collection<ClassNode> = listOf(node)): Class<*> {
    val loaded = loadOutput(node, classes)
    listOf("", "hello", "日本語\u0000🔐").forEachIndexed { index, value ->
      val method = loaded.getMethod("text$index")
      assertEquals(value, method.invoke(null))
      assertSame(value.intern(), method.invoke(null))
      assertSame(method.invoke(null), method.invoke(null))
    }
    return loaded
  }

  @Test fun `custom codec uses its effective key and decryptor in classes and interfaces`() {
    for (inInterface in listOf(false, true)) {
      var generated = 0
      val codec = object : StringEncryptionCodec {
        override fun encrypt(value: String, key: Int) = StringEncryptionResult("xx$value", 2)
        override fun generateDecryptor(owner: String, method: MethodNode) {
          assertEquals("app/Strings", owner)
          generated++
          method.instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
          method.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
          method.instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "substring", "(I)Ljava/lang/String;", false))
          method.instructions.add(InsnNode(Opcodes.ARETURN))
          method.maxStack = 2
          method.maxLocals = 2
        }
      }
      val passes = transformers {
        string {
          this.codec = codec
          includeConstantFields = false
        }
      }
      val node = owner(inInterface)
      val context = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
      passes.single().transform(context)
      assertEquals(1, generated)
      assertRuntime(node, context.classes.values)
    }
  }

  @Test fun `literal sites split effective keys with class and site context`() {
    val effectiveKeys = mutableListOf<Int>()
    val codec = object : StringEncryptionCodec {
      override fun encrypt(value: String, key: Int): StringEncryptionResult {
        effectiveKeys += key
        return StringEncryptionResult("xx$value", key)
      }
      override fun generateDecryptor(owner: String, method: MethodNode) {
        method.instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
        method.instructions.add(InsnNode(Opcodes.ICONST_2))
        method.instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL,
          "java/lang/String", "substring", "(I)Ljava/lang/String;", false))
        method.instructions.add(InsnNode(Opcodes.ARETURN))
        method.maxStack = 2
        method.maxLocals = 2
      }
    }
    val node = owner()
    val transformed = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
    StringEncryptionTransformer(Random(11), codec).transform(transformed)
    val calls = node.methods.flatMap { method ->
      method.instructions.toArray().filterIsInstance<MethodInsnNode>()
        .filter { it.owner == node.name && it.desc == "(Ljava/lang/String;II)Ljava/lang/String;" }
        .map { method to it }
    }
    assertEquals(3, calls.size)
    calls.forEachIndexed { index, (method, call) ->
      val keyShare = call.previous.previous as LdcInsnNode
      val slot = call.previous as LdcInsnNode
      val context = Integer.rotateLeft(node.name.hashCode() xor (slot.cst as Int) * 0x3C6EF35F, 13) * -1640531527
      assertNotEquals(effectiveKeys[index], keyShare.cst,
        "${method.name} must not expose the codec's effective key as the static key argument")
      assertEquals(effectiveKeys[index], (keyShare.cst as Int) xor context)
    }
    val mixerClass = transformed.classes.values.single { it !== node }
    val keyMixers = mixerClass.methods.filter { method ->
      method.access and Opcodes.ACC_SYNTHETIC != 0 && method.desc == "(III)I" &&
        method.instructions.toArray().any { it.opcode == Opcodes.IRETURN }
    }
    assertEquals(1, keyMixers.size)
    val keyMixer = keyMixers.single()
    assertTrue(node.methods.any { method ->
      method.instructions.toArray().filterIsInstance<MethodInsnNode>().any {
        it.owner == mixerClass.name && it.name == keyMixer.name && it.desc == keyMixer.desc
      }
    })
    assertRuntime(node, transformed.classes.values)
  }

  @Test fun `default XOR codec is executable in classes and interfaces`() {
    for (inInterface in listOf(false, true)) {
      val node = owner(inInterface)
      val context = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
      StringEncryptionTransformer(Random(1), com.peco2282.obfaryn.transformer.XorStringEncryptionCodec()).transform(context)
      assertRuntime(node, context.classes.values)
    }
  }

  @Test fun `rolling codec preserves arbitrary UTF16 code units and all key bits`() {
    val values = listOf("", "hello", "日本語\u0000🔐", "\uD800x\uDC00", "\u0000\uFFFF") +
      (0..65535).chunked(4096).map { codes -> String(codes.map(Int::toChar).toCharArray()) }
    val codec = com.peco2282.obfaryn.transformer.RollingStringEncryptionCodec()
    for (inInterface in listOf(false, true)) {
      val node = owner(inInterface).apply { methods.clear() }
      val decoder = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "decode",
        "(Ljava/lang/String;I)Ljava/lang/String;", null, null)
      codec.generateDecryptor(node.name, decoder)
      node.methods.add(decoder)
      val loaded = loadOutput(node)
      val method = loaded.getMethod("decode", String::class.java, Int::class.javaPrimitiveType)
      for (key in listOf(0, 1, -1, Int.MIN_VALUE, Int.MAX_VALUE, 0x12345678, 0x12345778)) {
        for (value in values) {
          val encrypted = codec.encrypt(value, key)
          assertEquals(value, method.invoke(null, encrypted.payload, encrypted.key))
          assertEquals(encrypted, codec.encrypt(value, key))
        }
      }
    }
    assertNotEquals(codec.encrypt("same", 1).payload, codec.encrypt("same", 257).payload)
  }

  @Test fun `XOR codec preserves arbitrary UTF16 code units and all key bits`() {
    // Mirrors the rolling-codec case: the XOR codec now encodes per UTF-16 code unit, so a lone
    // surrogate round-trips. With the previous UTF-8 round-trip "\uD800x\uDC00" came back as U+FFFD.
    val values = listOf("", "hello", "日本語\u0000🔐", "\uD800x\uDC00", "\u0000\uFFFF") +
      (0..65535).chunked(4096).map { codes -> String(codes.map(Int::toChar).toCharArray()) }
    val codec = com.peco2282.obfaryn.transformer.XorStringEncryptionCodec()
    for (inInterface in listOf(false, true)) {
      val node = owner(inInterface).apply { methods.clear() }
      val decoder = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "decode",
        "(Ljava/lang/String;I)Ljava/lang/String;", null, null)
      codec.generateDecryptor(node.name, decoder)
      node.methods.add(decoder)
      val loaded = loadOutput(node)
      val method = loaded.getMethod("decode", String::class.java, Int::class.javaPrimitiveType)
      for (key in listOf(0, 1, -1, Int.MIN_VALUE, Int.MAX_VALUE, 0x12345678, 0x12345778)) {
        for (value in values) {
          val encrypted = codec.encrypt(value, key)
          assertEquals(value, method.invoke(null, encrypted.payload, encrypted.key))
          assertEquals(encrypted, codec.encrypt(value, key))
        }
      }
    }
  }

  @Test fun `large encrypted payloads fit the constant pool and remain cached`() {
    for (inInterface in listOf(false, true)) {
      val value = "a".repeat(60000)
      val node = owner(inInterface).apply {
        methods.clear()
        methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "large", "()Ljava/lang/String;", null, null).apply {
          instructions.add(LdcInsnNode(value))
          instructions.add(InsnNode(Opcodes.ARETURN))
          maxStack = 1
        })
      }
      val context = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
      StringEncryptionTransformer(Random(3)).transform(context)
      val method = loadOutput(node, context.classes.values).getMethod("large")
      assertEquals(value, method.invoke(null))
      assertSame(value.intern(), method.invoke(null))
    }
  }

  companion object {
    private val decoded = java.util.concurrent.atomic.AtomicInteger()
    @JvmStatic fun countedDecode(value: String, key: Int): String {
      decoded.incrementAndGet()
      return String(value.substring(key).toCharArray())
    }
  }

  @Test fun `cache avoids repeated decoding and preserves identity under concurrent calls`() {
    val codec = object : StringEncryptionCodec {
      override fun encrypt(value: String, key: Int) = StringEncryptionResult("xx$value", 2)
      override fun generateDecryptor(owner: String, method: MethodNode) {
        method.instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
        method.instructions.add(VarInsnNode(Opcodes.ILOAD, 1))
        method.instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC,
          "com/peco2282/obfaryn/core/StringEncryptionCodecTest", "countedDecode",
          "(Ljava/lang/String;I)Ljava/lang/String;", false))
        method.instructions.add(InsnNode(Opcodes.ARETURN))
        method.maxLocals = 2
        method.maxStack = 2
      }
    }
    for (inInterface in listOf(false, true)) {
      decoded.set(0)
      val node = owner(inInterface)
      // Read an encrypted literal while the owning class is still being initialized.
      node.fields.add(FieldNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
        "initial", "Ljava/lang/String;", null, null))
      node.methods.add(MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).apply {
        instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, node.name, "text1", "()Ljava/lang/String;", inInterface))
        instructions.add(FieldInsnNode(Opcodes.PUTSTATIC, node.name, "initial", "Ljava/lang/String;"))
        instructions.add(InsnNode(Opcodes.RETURN))
        maxStack = 1
      })
      val context = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
      StringEncryptionTransformer(Random(1), codec).transform(context)
      val loaded = assertRuntime(node, context.classes.values)
      assertSame("hello", loaded.getField("initial").get(null))
      assertEquals(3, decoded.get())
      val method = loaded.getMethod("text1")
      val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
      try {
        val results = pool.invokeAll((0 until 100).map {
          java.util.concurrent.Callable { method.invoke(null) }
        })
        results.forEach { assertSame("hello", it.get()) }
      } finally { pool.shutdownNow() }
      assertEquals(3, decoded.get())
    }
  }

  @Test fun `concurrent first reads publish the same interned literal`() {
    for (inInterface in listOf(false, true)) {
      val node = owner(inInterface)
      val context = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
      StringEncryptionTransformer(Random(8)).transform(context)
      val loaded = loadOutput(node, context.classes.values)
      val method = loaded.getMethod("text2")
      val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
      val barrier = java.util.concurrent.CyclicBarrier(4)
      try {
        val tasks = (0 until 4).map {
          java.util.concurrent.Callable {
            barrier.await(10, java.util.concurrent.TimeUnit.SECONDS)
            method.invoke(null)
          }
        }
        val results = pool.invokeAll(tasks, 15, java.util.concurrent.TimeUnit.SECONDS)
        results.forEach { assertSame("日本語\u0000🔐", it.get()) }
        assertSame(results.first().get(), method.invoke(null))
      } finally { pool.shutdownNow() }
    }
  }

  @Test fun `invalid decryptor declarations are rejected`() {
    for (changeSignature in listOf(false, true)) {
      val codec = object : StringEncryptionCodec {
        override fun encrypt(value: String, key: Int) = StringEncryptionResult(value, key)
        override fun generateDecryptor(owner: String, method: MethodNode) {
          if (changeSignature) method.desc = "()V"
        }
      }
      val node = owner()
      assertThrows(IllegalArgumentException::class.java) {
        StringEncryptionTransformer(Random(1), codec).transform(ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf()))
      }
    }
  }

  @Test fun `unused codec does not generate helpers`() {
    val codec = object : StringEncryptionCodec {
      override fun encrypt(value: String, key: Int): StringEncryptionResult = error("unused")
      override fun generateDecryptor(owner: String, method: MethodNode) = error("unused")
    }
    val node = owner().apply { methods.clear() }
    StringEncryptionTransformer(Random(1), codec).transform(ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf()))
    assertTrue(node.methods.isEmpty())
  }
}
