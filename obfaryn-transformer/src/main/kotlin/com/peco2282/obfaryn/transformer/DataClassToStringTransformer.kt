package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.TransformerReport
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode

/**
 * Neutralizes the original class- and field-name labels the Kotlin compiler bakes into a
 * `data class`'s synthetic `toString()`.
 *
 * `data class Foo(val bar: Int)` compiles `toString()` to a single
 * `invokedynamic StringConcatFactory.makeConcatWithConstants` whose bootstrap recipe argument is the
 * plaintext `"Foo(bar=\u0001)"` (one `\u0001` per field). That recipe is an ordinary string
 * constant: the renaming pass never rewrites it, so the original class and property names ride
 * through every name-mangling pass and reappear verbatim the moment the string layer is read. Data
 * model field names recovered from `toString()` are a documented self-analysis leak that renaming,
 * call indirection and even string encryption do not close (the decoder/key ship with the artifact).
 *
 * This pass rewrites the recipe to keep only its argument/constant control markers (`\u0001` TAG_ARG
 * and `\u0002` TAG_CONST), dropping every human-readable label character. `toString()` then
 * concatenates the same field *values* in the same order with no separators (e.g. `"107"` for
 * `Foo(bar=10, baz=7)`); the indy descriptor, argument count, stack shape and every `\u0002`-indexed
 * bootstrap constant are untouched, so no frame recomputation is required and
 * `equals`/`hashCode`/`componentN`/`copy` are unaffected.
 *
 * The same labels are removed from the `StringBuilder` chain emitted for JVM 8 targets, from the static
 * `toString-impl` of a value class, and from a `data object`, whose `toString()` is just its own name
 * and becomes empty.
 *
 * Scope guards, so hand-written display strings survive:
 *  - only `toString()Ljava/lang/String;` and a value class's `toString-impl`;
 *  - only on a class that declares a `component1` method (the data-class marker, possibly mangled as
 *    `component1-<hash>` or `component1$<module>`), a value class, or an `object` whose `toString()` returns
 *    its own simple name next to a generated constant `hashCode()`;
 *  - only recipes carrying the generated `name=\u0001` shape, so a custom `return "Player $n"`
 *    (recipe `"Player \u0001"`, no `=\u0001`) is left intact;
 *  - `StringBuilder` chains and value classes must also start with the generated `Foo(name=` label;
 *  - only bodies the transformation policy allows.
 *
 * Runs before virtualization and string encryption ([order] 4 plus [before]) so the labels are gone
 * before any later pass can embed them in an interpreter program or encrypt them in place.
 *
 * Opt-in via [com.peco2282.obfaryn.core.ObfuscationConfig.stripDataClassToString]. Keep any class
 * whose `toString()` output is parsed at runtime (rare for a data class).
 *
 * @since 1.16.1
 */
class DataClassToStringTransformer : Transformer {
  /** Stable identifier used to register and report this pass. */
  override val id: String = StandardPassIds.DATA_CLASS_TOSTRING

  /** Early execution priority for removing labels before body-rewriting passes. */
  override val order: Int = 4

  /** Passes that must run after recipes have been scrubbed. */
  override val before: Set<String> = setOf(StandardPassIds.VIRTUALIZATION, StandardPassIds.STRING_ENCRYPTION)

  /** Generated `toString()` texts rewritten by the most recent invocation. */
  var count = 0
    private set

  /** Number of rewritten texts, rather than classes or methods. */
  override val transformedCount: Int get() = count

  /**
   * Resets [count] and strips labels from eligible generated `toString()` bodies in [context].
   * Recipes retain their argument and bootstrap-constant markers in their original order.
   */
  override fun transform(context: ObfuscationContext) {
    count = 0
    for (owner in context.classes.values) {
      val dataClass = owner.methods.any { it.name == COMPONENT1 || it.name.startsWith("$COMPONENT1-") ||
        it.name.startsWith("$COMPONENT1\$") }
      val toString = owner.methods.firstOrNull { method ->
        method.name == TO_STRING && method.desc == TO_STRING_DESC ||
          method.name == VALUE_TO_STRING && method.access and Opcodes.ACC_STATIC != 0 &&
          owner.methods.any { it.name == VALUE_BOX }
      } ?: continue
      if (!context.transformationPolicy.canTransformBody(owner, toString)) continue
      if (!dataClass && toString.name == TO_STRING) {
        scrubDataObject(owner, toString)
        continue
      }
      scrubBuilderChain(owner, toString)
      var insn = toString.instructions.first
      while (insn != null) {
        if (insn is InvokeDynamicInsnNode &&
          insn.bsm?.owner == STRING_CONCAT_FACTORY &&
          insn.bsm?.name == MAKE_CONCAT
        ) {
          val args = insn.bsmArgs
          val recipe = args?.getOrNull(0) as? String
          if (recipe != null && recipe.contains(GENERATED_LABEL) &&
            (dataClass || startsWithGeneratedLabel(owner, recipe))) {
            val stripped = buildString(recipe.length) {
              for (c in recipe) if (c == TAG_ARG || c == TAG_CONST) append(c)
            }
            if (stripped != recipe) {
              args[0] = stripped
              count++
            }
          }
        }
        insn = insn.next
      }
    }
  }

  /** Removes every `append("label")` of a generated chain and its closing `append(')')`. */
  private fun scrubBuilderChain(owner: ClassNode, method: MethodNode) {
    val instructions = method.instructions.toArray().filter { it.opcode >= 0 }
    val labels = instructions.zipWithNext().filter { (push, append) ->
      append is MethodInsnNode && append.owner == "java/lang/StringBuilder" && append.name == "append" && when (push) {
        is LdcInsnNode -> push.cst is String && append.desc == "(Ljava/lang/String;)Ljava/lang/StringBuilder;"
        is IntInsnNode -> push.operand == ')'.code && append.desc == "(C)Ljava/lang/StringBuilder;"
        else -> false
      }
    }
    val first = (labels.firstOrNull()?.first as? LdcInsnNode)?.cst as? String ?: return
    if (!first.endsWith('=') || !startsWithGeneratedLabel(owner, first)) return
    for ((push, append) in labels) {
      method.instructions.remove(push)
      method.instructions.remove(append)
    }
    count++
  }

  /** `data object Foo`: `toString()` returns `"Foo"` and `hashCode()` a compile-time constant. */
  private fun scrubDataObject(owner: ClassNode, method: MethodNode) {
    if (owner.fields.none { it.name == "INSTANCE" && it.desc == "L${owner.name};" && it.access and Opcodes.ACC_STATIC != 0 }) return
    fun constant(node: MethodNode): Any? = node.instructions.toArray().filter { it.opcode >= 0 }
      .takeIf { it.size == 2 }?.first()?.let { (it as? LdcInsnNode)?.cst ?: (it as? IntInsnNode)?.operand }
    if (owner.methods.none { it.name == "hashCode" && it.desc == "()I" && constant(it) is Int }) return
    val name = constant(method) as? String ?: return
    if (name.isEmpty() || !named(owner, name)) return
    method.instructions.toArray().filterIsInstance<LdcInsnNode>().single().cst = ""
    count++
  }

  private fun startsWithGeneratedLabel(owner: ClassNode, text: String): Boolean =
    '(' in text && named(owner, text.substringBefore('('))

  private fun named(owner: ClassNode, simpleName: String): Boolean =
    owner.name == simpleName || owner.name.endsWith("/$simpleName") || owner.name.endsWith("\$$simpleName")

  /** Reports the most recent invocation's rewritten-text count under the `scrubbed` metric. */
  override fun report(): TransformerReport =
    TransformerReport(id, metrics = mapOf("scrubbed" to count.toLong()))

  private companion object {
    const val TO_STRING = "toString"
    const val TO_STRING_DESC = "()Ljava/lang/String;"
    const val COMPONENT1 = "component1"
    const val VALUE_TO_STRING = "toString-impl"
    const val VALUE_BOX = "box-impl"
    const val STRING_CONCAT_FACTORY = "java/lang/invoke/StringConcatFactory"
    const val MAKE_CONCAT = "makeConcatWithConstants"

    /** StringConcatFactory recipe control markers: an argument slot and a bootstrap-constant slot. */
    const val TAG_ARG = '\u0001'
    const val TAG_CONST = '\u0002'

    /** The `property=<arg>` fragment every Kotlin-generated data-class toString recipe contains. */
    const val GENERATED_LABEL = "=\u0001"
  }
}
