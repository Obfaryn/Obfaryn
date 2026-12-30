package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.NumberObfuscationSite
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.NumberObfuscationSelector
import com.peco2282.obfaryn.api.transformer.NumberObfuscationStrategy
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.forEachTransformableMethod
import org.objectweb.asm.Opcodes
import com.peco2282.obfaryn.bytecode.asm.InstructionEditor
import org.objectweb.asm.tree.*
import java.util.Random

class NumberObfuscationTransformer @JvmOverloads constructor(
  private val random: Random,
  private val strategy: NumberObfuscationStrategy = DefaultNumberObfuscationStrategy(),
  private val selector: NumberObfuscationSelector = DefaultNumberObfuscationSelector(),
) : Transformer {
  override val isolatedBodyFeature = BodyFeature.NUMBERS
  override val transformedCount: Int get() = count
  override val id = StandardPassIds.NUMBER_OBFUSCATION
  override val order = 30
  var count = 0
    private set

  /** Whether the active [strategy] resists constant folding (see [NumberObfuscationStrategy.foldResistant]). */
  val strategyFoldResistant: Boolean get() = strategy.foldResistant

  /**
   * When set, enables external-storage mode: each selected numeric literal is appended to this shared
   * store (one archive resource, materialized by [ConstantStoreMaterializer]) and its site reconstructs
   * the value through [com.peco2282.obfaryn.runtime.ConstantStore] by byte offset instead of being
   * replaced with an arithmetic expression. The offset is an ordinary int constant, so a later
   * arithmetic pass obfuscates it too. Null (the default) keeps the original arithmetic behavior
   * exactly (byte-identical output). Set once before [transform]; not thread-safe.
   */
  var constantStore: ConstantBlobBuilder? = null

  /**
   * When true, a selected `float`/`double` literal is hoisted out of its method body into a
   * synthesized `private static final` field of the owning class and replaced at the site with a
   * single `GETSTATIC`, instead of an inline arithmetic expression. The field is assigned once in
   * `<clinit>` (NOT via a `ConstantValue` attribute, so the JVM and decompilers do not re-inline it),
   * and that one cold assignment carries the obfuscated value — [strategy]'s expression when it
   * supports the type, otherwise a plain load. This keeps a hot, non-virtualizable method's steady
   * state at one field read while still removing the plaintext literal from its body; the per-value
   * obfuscation runs once at class initialization rather than on every call.
   *
   * A class with an in-archive ancestor that has its own initializer keeps the inline expression: that
   * initializer can call into this class before the fields are assigned.
   *
   * Applies to `float`/`double` only (inline `int`/`long` arithmetic is already cheap) and only when
   * [constantStore] is null, so external-storage mode takes precedence for a value it would store.
   * Null/false (the default) is byte-identical to the inline path. Set once before [transform].
   */
  var floatingPointFields: Boolean = false

  override fun skipReason(context: ObfuscationContext, owner: ClassNode,
    method: MethodNode): String = "no-numeric-literals-or-selector-strategy-exclusion"

  /** A pending hoist of a floating-point literal into a synthesized field, applied after the scan. */
  private class Hoist(val owner: ClassNode, val name: String, val descriptor: String, val value: Number)

  override fun transform(context: ObfuscationContext) {
    count = 0
    val hoists = mutableListOf<Hoist>()
    // Per-class field pool: dedup equal values (by raw bits + type) to one field, and track used
    // names so a synthesized name never collides with an existing or earlier-synthesized one.
    val fieldsByOwner = HashMap<String, MutableMap<Pair<String, Long>, String>>()
    val usedNames = HashMap<String, MutableSet<String>>()
    val earlyExecution = HashMap<String, Boolean>()
    context.forEachTransformableMethod(BodyFeature.NUMBERS) { node, method ->
      for (insn in InstructionEditor.snapshot(method)) {
        val value: Number = when (insn) {
          is LdcInsnNode -> insn.cst as? Number ?: continue
          is IntInsnNode -> if (insn.opcode == Opcodes.BIPUSH || insn.opcode == Opcodes.SIPUSH) insn.operand else continue
          is InsnNode -> when (insn.opcode) {
            in Opcodes.ICONST_M1..Opcodes.ICONST_5 -> insn.opcode - Opcodes.ICONST_0
            Opcodes.LCONST_0 -> 0L
            Opcodes.LCONST_1 -> 1L
            Opcodes.FCONST_0 -> 0.0f
            Opcodes.FCONST_1 -> 1.0f
            Opcodes.FCONST_2 -> 2.0f
            Opcodes.DCONST_0 -> 0.0
            Opcodes.DCONST_1 -> 1.0
            else -> continue
          }
          else -> continue
        }
        if (value !is Int && value !is Long && value !is Float && value !is Double) continue
        if (!selector.shouldTransform(NumberObfuscationSite(context, node, method, insn, value), random)) continue
        val store = constantStore
        // Field-hoist mode for float/double (not in <clinit>, which is already cold and is where the
        // hoisted assignment itself lands). Replace the site with GETSTATIC of a per-class field.
        if (store == null && floatingPointFields && (value is Float || value is Double) &&
          method.name != "<clinit>" && canHoldFields(node) &&
          !earlyExecution.getOrPut(node.name) { ancestorInitializerRuns(context, node) }) {
          val descriptor = if (value is Float) "F" else "D"
          val key = descriptor to rawBits(value)
          val name = fieldsByOwner.getOrPut(node.name) { HashMap() }.getOrPut(key) {
            val used = usedNames.getOrPut(node.name) { node.fields.mapTo(HashSet()) { it.name } }
            var index = used.size
            var candidate: String
            // Synthesized-field name stem; renamed away like any application field when renaming runs.
            do { candidate = "obfFpConst$index"; index++ } while (!used.add(candidate))
            hoists += Hoist(node, candidate, descriptor, value)
            candidate
          }
          InstructionEditor.replace(method, insn, InsnList().apply {
            add(FieldInsnNode(Opcodes.GETSTATIC, node.name, name, descriptor))
          })
          count++
          continue
        }
        val list = if (store != null) externalLoad(store, value) else when (value) {
          is Int -> strategy.generateInt(value, random)
          is Long -> strategy.generateLong(value, random)
          is Float -> strategy.generateFloat(value, random)
          is Double -> strategy.generateDouble(value, random)
          else -> null
        } ?: continue
        require(list.size() > 0) { "NumberObfuscationStrategy must generate a non-empty expression or return null" }
        InstructionEditor.replace(method, insn, list)
        count++
      }
    }
    materializeHoists(hoists)
  }

  /** Declares each synthesized field and assigns it (obfuscated) once in its class initializer. */
  private fun materializeHoists(hoists: List<Hoist>) {
    for ((owner, byClass) in hoists.groupBy { it.owner }) {
      val clinit = owner.methods.firstOrNull { it.name == "<clinit>" && it.desc == "()V" }
        ?: MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).also {
          it.instructions.add(InsnNode(Opcodes.RETURN)); owner.methods.add(it)
        }
      val initializers = InsnList()
      for (hoist in byClass) {
        owner.fields.add(FieldNode(
          Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL or Opcodes.ACC_SYNTHETIC,
          hoist.name, hoist.descriptor, null, null))
        // The ONE cold assignment carries the obfuscation; added after the scan so it is never
        // re-scanned by this pass. Fall back to a plain load when the strategy has no expression.
        val expression = when (val value = hoist.value) {
          is Float -> strategy.generateFloat(value, random)
          is Double -> strategy.generateDouble(value, random)
          else -> null
        } ?: InsnList().apply { add(LdcInsnNode(hoist.value)) }
        initializers.add(expression)
        initializers.add(FieldInsnNode(Opcodes.PUTSTATIC, owner.name, hoist.name, hoist.descriptor))
      }
      InstructionEditor.prepend(clinit, initializers)
    }
  }

  /** Whether an in-archive ancestor of [node] has an initializer that runs before the one of [node]. */
  private fun ancestorInitializerRuns(context: ObfuscationContext, node: ClassNode): Boolean {
    val pending = ArrayDeque(listOfNotNull(node.superName) + node.interfaces)
    val seen = HashSet<String>()
    while (pending.isNotEmpty()) {
      val ancestor = pending.removeFirst().takeIf(seen::add)?.let(context::findClass) ?: continue
      if (ancestor.methods.any { it.name == "<clinit>" }) return true
      ancestor.superName?.let(pending::add)
      pending += ancestor.interfaces
    }
    return false
  }

  private fun canHoldFields(node: ClassNode): Boolean =
    node.access and (Opcodes.ACC_INTERFACE or Opcodes.ACC_ANNOTATION or Opcodes.ACC_MODULE) == 0

  private fun rawBits(value: Number): Long =
    if (value is Float) value.toRawBits().toLong() else (value as Double).toRawBits()

  /** Loads [value] from the external store by byte offset, pushing it with its original JVM type. */
  private fun externalLoad(store: ConstantBlobBuilder, value: Number): InsnList {
    val (offset, name, desc) = when (value) {
      is Int -> Triple(store.addInt(value), "intAt", "(I)I")
      is Long -> Triple(store.addLong(value), "longAt", "(I)J")
      is Float -> Triple(store.addFloat(value), "floatAt", "(I)F")
      is Double -> Triple(store.addDouble(value), "doubleAt", "(I)D")
      else -> error("unsupported numeric type: ${value.javaClass}")
    }
    return InsnList().apply {
      add(LdcInsnNode(offset))
      add(MethodInsnNode(Opcodes.INVOKESTATIC, ConstantBlobBuilder.READER, name, desc, false))
    }
  }
}
