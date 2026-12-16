package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.TransformerReport
import org.objectweb.asm.tree.InvokeDynamicInsnNode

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
 * Scope guards, so hand-written display strings survive:
 *  - only `toString()Ljava/lang/String;`;
 *  - only on a class that declares a `component1` method (the data-class marker);
 *  - only recipes carrying the generated `name=\u0001` shape, so a custom `return "Player $n"`
 *    (recipe `"Player \u0001"`, no `=\u0001`) is left intact;
 *  - only bodies the transformation policy allows.
 *
 * Runs before virtualization and string encryption ([order] 4 plus [before]) so the labels are gone
 * before any later pass can embed them in an interpreter program or encrypt them in place.
 *
 * Opt-in via [com.peco2282.obfaryn.core.ObfuscationConfig.stripDataClassToString]. Keep any class
 * whose `toString()` output is parsed at runtime (rare for a data class).
 */
class DataClassToStringTransformer : Transformer {
  /** Stable identifier used to register and report this pass. */
  override val id: String = StandardPassIds.DATA_CLASS_TOSTRING

  /** Early execution priority for removing labels before body-rewriting passes. */
  override val order: Int = 4

  /** Passes that must run after recipes have been scrubbed. */
  override val before: Set<String> = setOf(StandardPassIds.VIRTUALIZATION, StandardPassIds.STRING_ENCRYPTION)

  /** Recipes rewritten by the most recent invocation. */
  var count = 0
    private set

  /** Number of rewritten recipes, rather than classes or methods. */
  override val transformedCount: Int get() = count

  /**
   * Resets [count] and strips labels from eligible concatenation recipes in [context].
   * Recipes retain their argument and bootstrap-constant markers in their original order.
   */
  override fun transform(context: ObfuscationContext) {
    count = 0
    for (owner in context.classes.values) {
      if (owner.methods.none { it.name == COMPONENT1 }) continue
      val toString = owner.methods.firstOrNull { it.name == TO_STRING && it.desc == TO_STRING_DESC } ?: continue
      if (!context.transformationPolicy.canTransformBody(owner, toString)) continue
      var insn = toString.instructions.first
      while (insn != null) {
        if (insn is InvokeDynamicInsnNode &&
          insn.bsm?.owner == STRING_CONCAT_FACTORY &&
          insn.bsm?.name == MAKE_CONCAT
        ) {
          val args = insn.bsmArgs
          val recipe = args?.getOrNull(0) as? String
          if (recipe != null && recipe.contains(GENERATED_LABEL)) {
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

  /** Reports the most recent invocation's rewritten-recipe count under the `scrubbed` metric. */
  override fun report(): TransformerReport =
    TransformerReport(id, metrics = mapOf("scrubbed" to count.toLong()))

  private companion object {
    const val TO_STRING = "toString"
    const val TO_STRING_DESC = "()Ljava/lang/String;"
    const val COMPONENT1 = "component1"
    const val STRING_CONCAT_FACTORY = "java/lang/invoke/StringConcatFactory"
    const val MAKE_CONCAT = "makeConcatWithConstants"

    /** StringConcatFactory recipe control markers: an argument slot and a bootstrap-constant slot. */
    const val TAG_ARG = '\u0001'
    const val TAG_CONST = '\u0002'

    /** The `property=<arg>` fragment every Kotlin-generated data-class toString recipe contains. */
    const val GENERATED_LABEL = "=\u0001"
  }
}
