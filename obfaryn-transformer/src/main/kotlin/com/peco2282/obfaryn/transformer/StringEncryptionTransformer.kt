package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.KeyChainMixer
import com.peco2282.obfaryn.api.transformer.KeySeedSource
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.StringEncryptionCodec
import com.peco2282.obfaryn.api.transformer.Transformer
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import com.peco2282.obfaryn.bytecode.asm.InstructionEditor
import org.objectweb.asm.tree.*
import java.util.Random

class StringEncryptionTransformer(
  private val random: Random,
  private val codec: StringEncryptionCodec = RollingStringEncryptionCodec(),
  /**
   * When set, binds every effective key to a whole-archive integrity digest: the per-build secret is
   * folded into each stored key and the mixer gains a load-bearing runtime seed term. Null keeps the
   * original, digest-independent behavior exactly.
   */
  private val keySeed: KeySeedSource? = null,
  /**
   * When set, chains decode keys to execution order: within each straight-line run of >=2 decode
   * sites a per-method accumulator (seeded/advanced by this mixer) is folded into every stored key,
   * so a site lifted out of its flow recovers the wrong key. Null keeps the original behavior exactly
   * (byte-identical output).
   */
  private val keyChain: KeyChainMixer? = null,
) : Transformer {
  override val isolatedBodyFeature = BodyFeature.STRINGS
  override val transformedCount: Int get() = count
  override val id = StandardPassIds.STRING_ENCRYPTION
  override val order = 20
  // The injected decryptor can contain branches (e.g. the XOR codec's decode loop). Recompute
  // stack-map frames on output so a pluggable codec does not have to hand-write FrameNodes — the
  // InstructionBuilder-based codecs emit no frames and would otherwise fail JVM verification.
  override val requiresFrameRecomputation = true
  var count = 0
    private set

  /**
   * When set, enables external-storage mode: each encrypted payload is appended to this shared store
   * (one archive resource, materialized by [ConstantStoreMaterializer]) instead of being carried as an
   * inline constant-pool entry, and each use site reconstructs its payload through the injected
   * [com.peco2282.obfaryn.runtime.ConstantStore] reader. The key handling, per-class cache and decoder
   * are unchanged. Null (the default) keeps the original inline behavior exactly (byte-identical
   * output). Set once before [transform]; not thread-safe.
   */
  var constantStore: ConstantBlobBuilder? = null

  /**
   * When set, each injected per-class decryptor's original method identity (`owner.name(descriptor)`)
   * is added here so a later pass can virtualize the decoder itself (OSS-1). Registration happens at
   * this pass's order (before renaming), so the identities match the ones a pre-rename follow-up pass
   * sees. The per-site cache ([cacheName]) is unchanged, so virtualizing the decryptor keeps
   * interpreter overhead to the first access of each string site. Null (default) registers nothing
   * and keeps the original behavior exactly.
   */
  var decoderTargets: MutableSet<String>? = null

  /**
   * When non-empty, each class picks one codec from this pool (via [random]) and uses it for both
   * [StringEncryptionCodec.encrypt] of its literals and the single [StringEncryptionCodec.generateDecryptor]
   * it emits, so the decode scheme varies from class to class within one archive. A static attack that
   * recognizes one codec and reimplements its decoder once no longer covers every class -- the analyst
   * must handle each class's scheme or fall back to running the per-class decoder. (Oracle removal and
   * per-site variance are a separate, stronger layer; this is the baseline diversity knob.) Null or
   * empty (the default) uses [codec] for every class, so output stays byte-identical to builds without
   * the option. All pooled codecs must satisfy the [StringEncryptionCodec] round-trip invariant. Set
   * once before [transform]; not thread-safe.
   */
  var codecPool: List<StringEncryptionCodec>? = null

  override fun skipReason(context: ObfuscationContext, owner: ClassNode,
    method: MethodNode): String = when {
    owner.version and 0xffff < Opcodes.V1_8 -> "requires-java8-classfile"
    owner.access and (Opcodes.ACC_ANNOTATION or Opcodes.ACC_MODULE) != 0 -> "unsupported-class-kind"
    else -> "no-eligible-string-literals"
  }

  override fun transform(context: ObfuscationContext) {
    count = 0
    var mixerOwner: String
    do { mixerOwner = "obf/" + "S" + java.lang.Long.toUnsignedString(random.nextLong(), 36) }
    while (context.hasClass(mixerOwner) || context.hasResource("$mixerOwner.class"))
    val mixerName = "m" + java.lang.Long.toUnsignedString(random.nextLong(), 36)
    var mixerUsed = false
    for (node in context.classes.values) {
      // Mask the minor-version bits: a preview class has minor 0xFFFF, so a bare `node.version`
      // is negative and spuriously compares below V1_8, silently skipping string encryption. The
      // sibling skipReason above already masks; keep the two consistent.
      if (node.version and 0xffff < Opcodes.V1_8 || node.access and Opcodes.ACC_ANNOTATION != 0 || node.access and Opcodes.ACC_MODULE != 0) continue
      // Pick this class's codec once, so its literals and its generated decryptor agree. The draw
      // happens only when a pool is supplied; with none, the stream is untouched and output is
      // byte-identical to the single-codec path.
      val classCodec = codecPool?.takeIf { it.isNotEmpty() }?.let { it[random.nextInt(it.size)] } ?: codec
      val helper = uniqueName(node)
      var accessor: String
      do { accessor = uniqueName(node) } while (accessor == helper)
      var cacheName: String
      do { cacheName = "v$" + java.lang.Long.toUnsignedString(random.nextLong(), 36) }
      while (node.fields.any { it.name == cacheName })
      val largeHelpers = mutableListOf<MethodNode>()
      val reserved = mutableSetOf(helper, accessor)
      var slots = 0
      for (method in node.methods) {
        if (!context.transformationPolicy.canTransformBody(node, method, BodyFeature.STRINGS)) continue
        desugarStringConcats(method)
        // Key chaining (keyChain != null only): group inline decode sites by straight-line basic
        // block so a run of >=2 shares a per-method accumulator. Computed on the post-desugar,
        // pre-replacement instructions; the snapshot below holds the same LDC nodes as keys.
        val blockOf: Map<AbstractInsnNode, Int> = if (keyChain != null) basicBlockIds(method) else emptyMap()
        val stringsInBlock = HashMap<Int, Int>()
        if (keyChain != null) for (insn in method.instructions)
          if (insn is LdcInsnNode && insn.cst is String) stringsInBlock.merge(blockOf.getValue(insn), 1, Int::plus)
        val chains = HashMap<Int, BlockChain>()
        var accLocal = -1
        var decodedLocal = -1
        for (insn in InstructionEditor.snapshot(method)) {
          if (insn !is LdcInsnNode || insn.cst !is String) continue
          val value = insn.cst as String
          val key = random.nextInt()
          val encrypted = classCodec.encrypt(value, key)
          val replacement = InsnList()
          val slot = slots++
          // Slots are unique within the owning class, so this binds the effective key to both
          // class and literal site without adding another argument at every use site.
          val context = literalContext(node.name, slot)
          // Fold the per-build secret in; it is digest-independent, so stored constants stay stable
          // and the mixer's runtime seed term (added in keyMixer) cancels it only when untampered.
          val keyShare = encrypted.key xor context xor (keySeed?.secret ?: 0)
          val inInterface = node.access and Opcodes.ACC_INTERFACE != 0
          // External storage has no constant-pool size limit, so it subsumes the oversize-literal
          // path: every payload goes to the store and the large-literal assembly branch is unused.
          if (constantStore != null || modifiedUtf8Size(encrypted.payload) <= 65535) {
            val block = if (keyChain != null) blockOf.getValue(insn) else -1
            // Chain only when at least two inline-eligible string sites share one straight-line block.
            if (keyChain != null && (stringsInBlock[block] ?: 0) >= 2) {
              if (accLocal < 0) {
                accLocal = method.maxLocals; method.maxLocals += 2
                decodedLocal = method.maxLocals; method.maxLocals += 1
              }
              val chain = chains.getOrPut(block) { BlockChain(nonZero(random.nextInt())) }
              val contribution = keyChain.accumulatorAt(
                chain.runSalt, chain.siteSalts.toIntArray(), chain.plaintexts, chain.index)
              // Seed the accumulator once, right before the run's first decode, so it re-seeds on
              // every entry to the block (loops included).
              if (chain.index == 0) keyChain.emitSeed(replacement, accLocal, chain.runSalt)
              emitPayload(replacement, encrypted.payload)
              // Stored key is `keyShare ^ contribution`; the live accumulator is XORed back here, so
              // an in-order run cancels to keyShare while a lifted/out-of-order site stays corrupted.
              replacement.add(LdcInsnNode(keyShare xor contribution))
              replacement.add(VarInsnNode(Opcodes.LLOAD, accLocal))
              replacement.add(InsnNode(Opcodes.L2I))
              replacement.add(InsnNode(Opcodes.IXOR))
              replacement.add(LdcInsnNode(slot))
              replacement.add(MethodInsnNode(Opcodes.INVOKESTATIC, node.name, accessor,
                "(Ljava/lang/String;II)Ljava/lang/String;", inInterface))
              // Expose the decoded value so a strong mixer can fold it into the next advance.
              replacement.add(InsnNode(Opcodes.DUP))
              replacement.add(VarInsnNode(Opcodes.ASTORE, decodedLocal))
              val siteSalt = nonZero(random.nextInt())
              keyChain.emitAdvance(replacement, accLocal, siteSalt, decodedLocal)
              chain.siteSalts.add(siteSalt)
              chain.plaintexts.add(value)
              chain.index++
            } else {
              emitPayload(replacement, encrypted.payload)
              replacement.add(LdcInsnNode(keyShare))
              replacement.add(LdcInsnNode(slot))
              replacement.add(MethodInsnNode(Opcodes.INVOKESTATIC, node.name, accessor,
                "(Ljava/lang/String;II)Ljava/lang/String;", inInterface))
            }
          } else {
            var name: String
            do { name = uniqueName(node) } while (!reserved.add(name))
            largeHelpers += largeLiteralAccessor(node.name, name, accessor, cacheName,
              encrypted.payload, keyShare, slot, inInterface)
            replacement.add(MethodInsnNode(Opcodes.INVOKESTATIC, node.name, name, "()Ljava/lang/String;", inInterface))
          }
          InstructionEditor.replace(method, insn, replacement)
          count++
        }
      }
      if (slots > 0) {
        val inInterface = node.access and Opcodes.ACC_INTERFACE != 0
        val access = (if (inInterface) Opcodes.ACC_PUBLIC else Opcodes.ACC_PRIVATE) or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC
        val decryptor = MethodNode(access, helper, "(Ljava/lang/String;I)Ljava/lang/String;", null, null).also {
          classCodec.generateDecryptor(node.name, it)
          require(it.name == helper && it.desc == "(Ljava/lang/String;I)Ljava/lang/String;" && it.access == access) {
            "StringEncryptionCodec must preserve the decryptor name, descriptor and access flags"
          }
          require(it.instructions.size() > 0) { "StringEncryptionCodec must generate a decryptor body" }
        }
        node.methods.addAll(largeHelpers)
        node.methods.add(decryptor)
        decoderTargets?.add(node.name + "." + decryptor.name + decryptor.desc)
        node.methods.add(cachedAccessor(node.name, accessor, helper, mixerOwner, mixerName,
          cacheName, access, inInterface))
        mixerUsed = true
        val fieldAccess = (if (inInterface) Opcodes.ACC_PUBLIC else Opcodes.ACC_PRIVATE) or
          Opcodes.ACC_STATIC or Opcodes.ACC_FINAL or Opcodes.ACC_SYNTHETIC
        node.fields.add(FieldNode(fieldAccess, cacheName, "Ljava/util/concurrent/atomic/AtomicReferenceArray;", null, null))
        val initializer = node.methods.firstOrNull { it.name == "<clinit>" } ?: MethodNode(
          Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).also {
          it.instructions.add(InsnNode(Opcodes.RETURN))
          node.methods.add(it)
        }
        val setup = InsnList().apply {
          add(TypeInsnNode(Opcodes.NEW, "java/util/concurrent/atomic/AtomicReferenceArray"))
          add(InsnNode(Opcodes.DUP))
          add(LdcInsnNode(slots))
          add(MethodInsnNode(Opcodes.INVOKESPECIAL, "java/util/concurrent/atomic/AtomicReferenceArray", "<init>", "(I)V", false))
          add(FieldInsnNode(Opcodes.PUTSTATIC, node.name, cacheName, "Ljava/util/concurrent/atomic/AtomicReferenceArray;"))
        }
        InstructionEditor.prepend(initializer, setup)
        initializer.maxStack = maxOf(initializer.maxStack, 3)
      }
    }
    if (mixerUsed) context.putClass(keyMixer(mixerOwner, mixerName))
  }

  /**
   * Loads the decoder payload onto the stack: inline as an LDC in the default mode, or as a
   * [ConstantStore] lookup by byte offset and UTF-16 length when external storage is enabled. The
   * offset/length are ordinary int constants, so a later arithmetic pass obfuscates them too.
   */
  private fun emitPayload(replacement: InsnList, payload: String) {
    val store = constantStore
    if (store == null) {
      replacement.add(LdcInsnNode(payload))
      return
    }
    replacement.add(LdcInsnNode(store.add(payload)))
    replacement.add(LdcInsnNode(payload.length))
    replacement.add(MethodInsnNode(Opcodes.INVOKESTATIC, ConstantBlobBuilder.READER, "string",
      "(II)Ljava/lang/String;", false))
  }

  private fun modifiedUtf8Size(value: String): Long = value.sumOf { character ->
    when (character.code) { in 1..127 -> 1L; in 0..2047 -> 2L; else -> 3L }
  }

  /** Oversized payloads are assembled only on a cache miss, never on repeated reads. */
  private fun largeLiteralAccessor(owner: String, name: String, accessor: String, field: String,
    payload: String, keyShare: Int, slot: Int, inInterface: Boolean): MethodNode {
    val access = (if (inInterface) Opcodes.ACC_PUBLIC else Opcodes.ACC_PRIVATE) or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC
    return MethodNode(access, name, "()Ljava/lang/String;", null, null).apply {
      val miss = LabelNode()
      // A supertype initializer can call this method before our <clinit> has run.
      instructions.add(InsnNode(Opcodes.ACONST_NULL))
      instructions.add(VarInsnNode(Opcodes.ASTORE, 0))
      instructions.add(FieldInsnNode(Opcodes.GETSTATIC, owner, field, "Ljava/util/concurrent/atomic/AtomicReferenceArray;"))
      instructions.add(JumpInsnNode(Opcodes.IFNULL, miss))
      instructions.add(FieldInsnNode(Opcodes.GETSTATIC, owner, field, "Ljava/util/concurrent/atomic/AtomicReferenceArray;"))
      instructions.add(LdcInsnNode(slot))
      instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/concurrent/atomic/AtomicReferenceArray", "get", "(I)Ljava/lang/Object;", false))
      instructions.add(VarInsnNode(Opcodes.ASTORE, 0))
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      instructions.add(JumpInsnNode(Opcodes.IFNULL, miss))
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      instructions.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/String"))
      instructions.add(InsnNode(Opcodes.ARETURN))
      instructions.add(miss)
      instructions.add(FrameNode(Opcodes.F_NEW, 1, arrayOf<Any>("java/lang/Object"), 0, null))
      instructions.add(TypeInsnNode(Opcodes.NEW, "java/lang/StringBuilder"))
      instructions.add(InsnNode(Opcodes.DUP))
      instructions.add(MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false))
      // Every UTF-16 code unit occupies at most three bytes in a CONSTANT_Utf8 entry.
      for (chunk in payload.chunked(20000)) {
        instructions.add(LdcInsnNode(chunk))
        instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false))
      }
      instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false))
      instructions.add(LdcInsnNode(keyShare))
      instructions.add(LdcInsnNode(slot))
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, owner, accessor, "(Ljava/lang/String;II)Ljava/lang/String;", inInterface))
      instructions.add(InsnNode(Opcodes.ARETURN))
      maxLocals = 1
      maxStack = 3
    }
  }

  /** Cache slots are fixed at build time; generated calls cannot grow the cache. */
  private fun cachedAccessor(owner: String, name: String, decoder: String,
    mixerOwner: String, mixerName: String, field: String,
    access: Int, inInterface: Boolean): MethodNode =
    MethodNode(access, name, "(Ljava/lang/String;II)Ljava/lang/String;", null, null).apply {
      val miss = LabelNode()
      fun cache() = instructions.add(FieldInsnNode(Opcodes.GETSTATIC, owner, field,
        "Ljava/util/concurrent/atomic/AtomicReferenceArray;"))
      fun read() {
        cache()
        instructions.add(VarInsnNode(Opcodes.ILOAD, 2))
        instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/concurrent/atomic/AtomicReferenceArray",
          "get", "(I)Ljava/lang/Object;", false))
      }
      val initialized = LabelNode()
      cache()
      instructions.add(JumpInsnNode(Opcodes.IFNONNULL, initialized))
      // Preserve LDC semantics during supertype initialization without depending on our cache.
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      emitEffectiveKey(instructions, owner, mixerOwner, mixerName, 1, 2)
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, owner, decoder,
        "(Ljava/lang/String;I)Ljava/lang/String;", inInterface))
      instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "intern", "()Ljava/lang/String;", false))
      instructions.add(InsnNode(Opcodes.ARETURN))
      instructions.add(initialized)
      instructions.add(FrameNode(Opcodes.F_NEW, 3,
        arrayOf<Any>("java/lang/String", Opcodes.INTEGER, Opcodes.INTEGER), 0, null))
      read()
      instructions.add(VarInsnNode(Opcodes.ASTORE, 3))
      instructions.add(VarInsnNode(Opcodes.ALOAD, 3))
      instructions.add(JumpInsnNode(Opcodes.IFNULL, miss))
      instructions.add(VarInsnNode(Opcodes.ALOAD, 3))
      instructions.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/String"))
      instructions.add(InsnNode(Opcodes.ARETURN))
      instructions.add(miss)
      instructions.add(FrameNode(Opcodes.F_NEW, 4,
        arrayOf<Any>("java/lang/String", Opcodes.INTEGER, Opcodes.INTEGER, "java/lang/Object"), 0, null))
      instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
      emitEffectiveKey(instructions, owner, mixerOwner, mixerName, 1, 2)
      instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, owner, decoder,
        "(Ljava/lang/String;I)Ljava/lang/String;", inInterface))
      // LDC strings are interned; retain identity across sites, classes, and concurrent first calls.
      instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "intern", "()Ljava/lang/String;", false))
      instructions.add(VarInsnNode(Opcodes.ASTORE, 4))
      cache()
      instructions.add(VarInsnNode(Opcodes.ILOAD, 2))
      instructions.add(InsnNode(Opcodes.ACONST_NULL))
      instructions.add(VarInsnNode(Opcodes.ALOAD, 4))
      instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/concurrent/atomic/AtomicReferenceArray",
        "compareAndSet", "(ILjava/lang/Object;Ljava/lang/Object;)Z", false))
      instructions.add(InsnNode(Opcodes.POP))
      read()
      instructions.add(TypeInsnNode(Opcodes.CHECKCAST, "java/lang/String"))
      instructions.add(InsnNode(Opcodes.ARETURN))
      maxLocals = 5
      maxStack = 5
    }

  private fun literalContext(owner: String, slot: Int): Int =
    Integer.rotateLeft(owner.hashCode() xor slot * 0x3C6EF35F, 13) * -1640531527

  private fun keyMixer(owner: String, name: String): ClassNode {
    val node = ClassNode().apply {
      version = Opcodes.V1_8
      access = Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER or Opcodes.ACC_SYNTHETIC
      this.name = owner
      superName = "java/lang/Object"
    }
    val method = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC,
      name, "(III)I", null, null)
    method.instructions.apply {
      add(VarInsnNode(Opcodes.ILOAD, 0))
      add(VarInsnNode(Opcodes.ILOAD, 1))
      add(VarInsnNode(Opcodes.ILOAD, 2))
      add(LdcInsnNode(0x3C6EF35F))
      add(InsnNode(Opcodes.IMUL))
      add(InsnNode(Opcodes.IXOR))
      add(LdcInsnNode(13))
      add(MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Integer", "rotateLeft", "(II)I", false))
      add(LdcInsnNode(-1640531527))
      add(InsnNode(Opcodes.IMUL))
      add(InsnNode(Opcodes.IXOR))
    }
    // The stack now holds `keyShare ^ context`. In key-binding mode fold in `^ carrier ^ keySeed()`
    // so the key is recovered only against an intact archive; the term is load-bearing, not a gate.
    keySeed?.emitSeedCorrection(node, method)
    method.instructions.add(InsnNode(Opcodes.IRETURN))
    method.maxStack = 4
    method.maxLocals = 3
    node.methods.add(method)
    return node
  }

  private fun emitEffectiveKey(code: InsnList, owner: String, mixerOwner: String, mixerName: String,
    keyShareSlot: Int, cacheSlot: Int) {
    code.add(VarInsnNode(Opcodes.ILOAD, keyShareSlot))
    code.add(LdcInsnNode(owner.hashCode()))
    code.add(VarInsnNode(Opcodes.ILOAD, cacheSlot))
    code.add(MethodInsnNode(Opcodes.INVOKESTATIC, mixerOwner, mixerName, "(III)I", false))
  }

  /** Moves StringConcatFactory recipe literals into ordinary LDC instructions so they are encrypted below. */
  private fun desugarStringConcats(method: MethodNode) {
    for (indy in InstructionEditor.snapshot(method).filterIsInstance<InvokeDynamicInsnNode>()) {
      if (indy.bsm.owner != "java/lang/invoke/StringConcatFactory" ||
        indy.bsm.name !in setOf("makeConcat", "makeConcatWithConstants")) continue
      val arguments = Type.getArgumentTypes(indy.desc)
      val slots = IntArray(arguments.size)
      var nextLocal = method.maxLocals
      for (index in arguments.indices) { slots[index] = nextLocal; nextLocal += arguments[index].size }
      method.maxLocals = nextLocal
      val replacement = InsnList()
      for (index in arguments.indices.reversed())
        replacement.add(VarInsnNode(arguments[index].getOpcode(Opcodes.ISTORE), slots[index]))
      replacement.add(TypeInsnNode(Opcodes.NEW, "java/lang/StringBuilder"))
      replacement.add(InsnNode(Opcodes.DUP))
      replacement.add(MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false))

      fun append(type: Type) {
        val descriptor = when (type.sort) {
          Type.BOOLEAN -> "(Z)Ljava/lang/StringBuilder;"
          Type.CHAR -> "(C)Ljava/lang/StringBuilder;"
          Type.BYTE, Type.SHORT, Type.INT -> "(I)Ljava/lang/StringBuilder;"
          Type.LONG -> "(J)Ljava/lang/StringBuilder;"
          Type.FLOAT -> "(F)Ljava/lang/StringBuilder;"
          Type.DOUBLE -> "(D)Ljava/lang/StringBuilder;"
          Type.OBJECT -> if (type.internalName == "java/lang/String") "(Ljava/lang/String;)Ljava/lang/StringBuilder;"
            else "(Ljava/lang/Object;)Ljava/lang/StringBuilder;"
          else -> "(Ljava/lang/Object;)Ljava/lang/StringBuilder;"
        }
        replacement.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", descriptor, false))
      }
      fun literal(value: String) {
        if (value.isEmpty()) return
        replacement.add(LdcInsnNode(value)); append(Type.getType(String::class.java))
      }
      fun constant(value: Any) {
        replacement.add(LdcInsnNode(value))
        append(when (value) {
          is Int -> Type.INT_TYPE
          is Long -> Type.LONG_TYPE
          is Float -> Type.FLOAT_TYPE
          is Double -> Type.DOUBLE_TYPE
          is String -> Type.getType(String::class.java)
          else -> Type.getType(Any::class.java)
        })
      }

      if (indy.bsm.name == "makeConcat") {
        for (index in arguments.indices) {
          replacement.add(VarInsnNode(arguments[index].getOpcode(Opcodes.ILOAD), slots[index])); append(arguments[index])
        }
      } else {
        val recipe = indy.bsmArgs.firstOrNull() as? String ?: continue
        var argumentIndex = 0
        var constantIndex = 1
        val text = StringBuilder()
        fun flush() { literal(text.toString()); text.setLength(0) }
        for (character in recipe) when (character) {
          '\u0001' -> {
            flush()
            if (argumentIndex >= arguments.size) continue
            replacement.add(VarInsnNode(arguments[argumentIndex].getOpcode(Opcodes.ILOAD), slots[argumentIndex]))
            append(arguments[argumentIndex++])
          }
          '\u0002' -> { flush(); if (constantIndex < indy.bsmArgs.size) constant(indy.bsmArgs[constantIndex++]) }
          else -> text.append(character)
        }
        flush()
        if (argumentIndex != arguments.size || constantIndex != indy.bsmArgs.size) continue
      }
      replacement.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false))
      InstructionEditor.replace(method, indy, replacement)
    }
  }

  private fun uniqueName(node: ClassNode): String {
    var name: String
    do { name = "v$" + java.lang.Long.toUnsignedString(random.nextLong(), 36) } while (node.methods.any { it.name == name })
    return name
  }

  /** Per-method accumulator state for one straight-line run of chained decode sites. */
  private class BlockChain(val runSalt: Int) {
    val siteSalts = mutableListOf<Int>()
    val plaintexts = mutableListOf<String>()
    var index = 0
  }

  private fun nonZero(value: Int): Int = if (value == 0) 1 else value

  /**
   * Assigns each instruction a basic-block id. A new block begins at every [LabelNode] (so no block
   * has an alternate entry point) and after every branch/switch/return/throw. Within a block,
   * instructions run strictly in order whenever the block is entered, which is what makes a chained
   * run's accumulator value deterministic at build time. Conservative (over-splitting is safe).
   */
  private fun basicBlockIds(method: MethodNode): Map<AbstractInsnNode, Int> {
    val ids = HashMap<AbstractInsnNode, Int>()
    var block = 0
    var afterBoundary = false
    for (insn in method.instructions) {
      if (insn is LabelNode) block++ else if (afterBoundary) block++
      ids[insn] = block
      afterBoundary = insn is JumpInsnNode || insn is TableSwitchInsnNode || insn is LookupSwitchInsnNode ||
        (insn is InsnNode && insn.opcode in intArrayOf(Opcodes.IRETURN, Opcodes.LRETURN, Opcodes.FRETURN,
          Opcodes.DRETURN, Opcodes.ARETURN, Opcodes.RETURN, Opcodes.ATHROW))
    }
    return ids
  }

}
