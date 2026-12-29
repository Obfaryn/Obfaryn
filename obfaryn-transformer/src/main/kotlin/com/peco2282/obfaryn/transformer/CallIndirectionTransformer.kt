package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.TransformerReport
import com.peco2282.obfaryn.runtime.internal.CallLinker
import com.peco2282.obfaryn.transformer.linkage.PrelinkGenerator
import com.peco2282.obfaryn.transformer.linkage.PrelinkRuntimeTransformer
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.commons.CodeSizeEvaluator
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.SimpleRemapper
import com.peco2282.obfaryn.bytecode.asm.InstructionEditor
import org.objectweb.asm.tree.*
import java.util.Random

/**
 * Hides ordinary call references behind encrypted linkage metadata and constant JVM call sites.
 * Must run after renaming: encrypted names are deliberately opaque to ASM remappers.
 * [includeClass] receives final internal names and should restrict fat JARs to application code.
 */
class CallIndirectionTransformer @JvmOverloads constructor(
  private val random: Random,
  private val prelink: Boolean = false,
  private val includeClass: ((String) -> Boolean)? = null,
) : Transformer {
  constructor(random: Random, includeClass: (String) -> Boolean) : this(random, false, includeClass)
  override val isolatedBodyFeature = BodyFeature.CALLS
  override val id = StandardPassIds.CALL_INDIRECTION
  override val order = 45
  override val requiresFrameRecomputation get() = prelink
  override val after = setOf(StandardPassIds.RENAME, StandardPassIds.CONTROL_FLOW,
    StandardPassIds.VIRTUALIZATION, StandardPassIds.STRING_ENCRYPTION, StandardPassIds.NUMBER_OBFUSCATION)
  private var calls = 0L
  private var skipped = 0L
  override fun report() = TransformerReport(id, mapOf("indirectedCalls" to calls, "skippedCalls" to skipped))

  override fun skipReason(context: ObfuscationContext, owner: ClassNode,
    method: MethodNode): String = when {
    !(includeClass?.invoke(owner.name) ?: context.transformationInputs.isApplicationClass(owner.name)) -> "outside-application-scope"
    owner.version and 0xffff < Opcodes.V1_8 -> "requires-java8-classfile"
    method.name.startsWith('<') -> "constructor-or-class-initializer"
    method.access and Opcodes.ACC_SYNTHETIC != 0 -> "synthetic-method"
    else -> "no-supported-invocations-or-classfile-capacity"
  }

  override fun transform(context: ObfuscationContext) {
    calls = 0
    skipped = 0
    val templateName = Type.getInternalName(CallLinker::class.java)
    var helperName: String
    do {
      helperName = "obf/" + "L" + java.lang.Long.toUnsignedString(random.nextLong(), 36)
    } while (context.hasClass(helperName) || context.hasResource("$helperName.class") ||
      context.hasClass("$helperName\$C") || context.hasResource("$helperName\$C.class"))
    val bootstrapA = Handle(Opcodes.H_INVOKESTATIC, helperName, "linkA",
      "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
        "Ljava/lang/String;III)Ljava/lang/invoke/CallSite;", false)
    val bootstrapB = Handle(Opcodes.H_INVOKESTATIC, helperName, "linkB",
      "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
        "ILjava/lang/String;II)Ljava/lang/invoke/CallSite;", false)
    for (owner in context.classes.values.toList()) {
      if (!(includeClass?.invoke(owner.name) ?: context.transformationInputs.isApplicationClass(owner.name)) || owner.version and 0xffff < Opcodes.V1_8) continue
      // Reserve constant-pool headroom before expanding each target into three encoded strings.
      // The conservative estimate also covers the new descriptor, name, bootstrap and key entries.
      val bytes = ClassWriter(0).also { owner.accept(it) }.toByteArray()
      val poolSize = ((bytes[8].toInt() and 255) shl 8) or (bytes[9].toInt() and 255)
      var budget = ((65535 - poolSize - 64) / 16).coerceAtLeast(0)
      val ownerSites = mutableListOf<InvokeDynamicInsnNode>()
      val siteNames = hashSetOf<String>()
      for (method in owner.methods) {
        // Constructors can contain uninitialized references. Leave their entire bodies alone.
        if (method.name.startsWith('<') || method.access and Opcodes.ACC_SYNTHETIC != 0 ||
          !context.transformationPolicy.canTransformBody(owner, method, BodyFeature.CALLS)) continue
        val size = CodeSizeEvaluator(null)
        method.accept(size)
        var codeBudget = ((65535 - size.maxSize) / 2).coerceAtLeast(0)
        for (call in InstructionEditor.snapshot(method).filterIsInstance<MethodInsnNode>()) {
          if (budget == 0 || codeBudget == 0 || call.owner.length + call.name.length + call.desc.length > 16379 ||
            call.opcode !in setOf(Opcodes.INVOKESTATIC, Opcodes.INVOKEVIRTUAL, Opcodes.INVOKEINTERFACE) ||
            call.owner.startsWith('[') || call.owner == "java/lang/Object" && call.name == "clone" ||
            call.owner == "java/lang/invoke/MethodHandle" ||
            call.owner == "java/lang/invoke/VarHandle" ||
            call.owner == "java/lang/invoke/MethodHandles" ||
            call.name in setOf("rotateLeft", "rotateRight", "reverseBytes") &&
              call.owner in setOf("java/lang/Integer", "java/lang/Long") ||
            call.owner == "java/lang/Class" && call.name == "forName") {
            skipped++
            continue
          }
          // Do not turn generated literal decoders and runtime helpers into extra linkage sites.
          val target = context.findClass(call.owner)?.methods?.firstOrNull { it.name == call.name && it.desc == call.desc }
          if (target != null && target.access and Opcodes.ACC_SYNTHETIC != 0) { skipped++; continue }
          val descriptor = if (call.opcode == Opcodes.INVOKESTATIC) call.desc else {
            // Protected superclass access can narrow the handle's receiver to the lookup class.
            val receiver = if (target != null && target.access and Opcodes.ACC_PROTECTED != 0 &&
              call.owner.substringBeforeLast('/', "") != owner.name.substringBeforeLast('/', "")) owner.name else call.owner
            Type.getMethodDescriptor(Type.getReturnType(call.desc),
              Type.getObjectType(receiver), *Type.getArgumentTypes(call.desc))
          }
          // The size includes one implicit receiver slot that a dynamic call site does not have.
          if ((Type.getArgumentsAndReturnSizes(descriptor) shr 2) - 1 > MAX_SITE_SLOTS) { skipped++; continue }
          // Unknown external protected methods cannot safely use a statically narrowed receiver.
          if (target == null && call.opcode != Opcodes.INVOKESTATIC && call.owner != owner.name &&
            call.owner != "java/lang/Object" && call.name == "clone") { skipped++; continue }
          val key = random.nextInt()
          var siteName: String
          do { siteName = "c" + Integer.toUnsignedString(random.nextInt(), 36) } while (!siteNames.add(siteName))
          // The bootstrap argument is only one key share. The effective metadata key also
          // depends on the actual caller and this call-site name, which the JVM supplies to the
          // bootstrap. Dumping the static arguments and invoking the decoder with [key] alone no
          // longer recovers every target in the archive.
          val effectiveKey = contextualKey(key, owner.name.replace('/', '.'), siteName)
          val metadata = pack(call.owner, call.name, call.desc, effectiveKey)
          val maskShare = random.nextInt()
          val keyShare = key xor Integer.rotateLeft(maskShare, siteName.hashCode() and 31)
          val encodedKind = call.opcode xor Integer.rotateLeft(keyShare xor maskShare, 3)
          val variantA = random.nextBoolean()
          val replacement = InvokeDynamicInsnNode(siteName,
            descriptor, if (variantA) bootstrapA else bootstrapB,
            *(if (variantA) arrayOf<Any>(metadata, keyShare, maskShare, encodedKind)
              else arrayOf<Any>(keyShare, metadata, encodedKind, maskShare)))
          InstructionEditor.replace(method, call, replacement)
          ownerSites += replacement
          calls++
          budget--
          codeBudget--
        }
      }
      if (prelink && ownerSites.isNotEmpty()) PrelinkGenerator.generate(owner, ownerSites)
    }
    if (calls > 0) {
      val names = mapOf(templateName to helperName, "$templateName\$SiteCache" to "$helperName\$C")
      for ((templateClass, outputClass) in names) {
        val template = ClassNode()
        CallLinker::class.java.getResourceAsStream("/$templateClass.class")!!.use {
          ClassReader(it).accept(template, ClassReader.SKIP_DEBUG)
        }
        val helper = ClassNode()
        template.accept(ClassRemapper(helper, SimpleRemapper(Opcodes.ASM9, names)))
        check(helper.name == outputClass)
        context.putClass(helper)
      }
    }
    if (prelink) PrelinkRuntimeTransformer.inject(context)
  }

  private fun encode(text: String, initialKey: Int): String {
    var key = initialKey
    return buildString(text.length * 4) {
      for (character in text) {
        key = key * 1664525 + 1013904223
        append((character.code xor (key ushr 16)).toString(16).padStart(4, '0'))
      }
    }
  }

  private fun contextualKey(key: Int, caller: String, siteName: String): Int {
    var mixed = key xor caller.hashCode()
    mixed = Integer.rotateLeft(mixed, 11) * -1640531527
    return mixed xor Integer.rotateLeft(siteName.hashCode(), 7)
  }

  private fun pack(owner: String, name: String, descriptor: String, key: Int): String {
    val encodedOwner = encode(owner, key)
    val encodedName = encode(name, key)
    return encodedOwner.length.toUInt().toString(16).padStart(8, '0') +
      encodedName.length.toUInt().toString(16).padStart(8, '0') +
      encodedOwner + encodedName + encode(descriptor, key)
  }

  private companion object {
    /** A method handle and its linkage appendix occupy two of the 255 argument slots of a linked call site. */
    const val MAX_SITE_SLOTS = 253
  }
}
