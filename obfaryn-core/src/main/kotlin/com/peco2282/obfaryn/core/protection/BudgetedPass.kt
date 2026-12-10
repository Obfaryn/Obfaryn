package com.peco2282.obfaryn.core.protection

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.context.ResourceEntry
import com.peco2282.obfaryn.api.protection.*
import com.peco2282.obfaryn.api.transformer.*
import org.objectweb.asm.ClassTooLargeException
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodTooLargeException
import org.objectweb.asm.Opcodes
import org.objectweb.asm.commons.CodeSizeEvaluator
import org.objectweb.asm.tree.*
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.BasicVerifier

internal data class MethodSize(val instructions: Int, val branches: Int, val bytes: Int) {
  companion object {
    fun of(method: MethodNode): MethodSize {
      val evaluator = CodeSizeEvaluator(null)
      method.accept(evaluator)
      return MethodSize(method.instructions.count { it.opcode >= 0 }, FeaturePolicy.branches(method), evaluator.maxSize)
    }
  }
}

/**
 * Class-atomic sandbox: helper fields, initializers, methods and injected classes commit together.
 * A rejected candidate never leaves partial constant extraction or a decoder without its cache.
 */
internal class BudgetedPass(
  private val delegate: Transformer,
  private val feature: BodyFeature,
  private val baseline: Map<String, MethodSize>,
  private val detailed: Boolean,
  private val operationCount: () -> Int?,
) : Transformer by delegate {
  private var result = TransformerReport(delegate.id)
  override fun report() = result

  override fun transform(context: ObfuscationContext) {
    val metrics = linkedMapOf<String, Long>()
    for (key in delegate.report().metrics.keys) metrics[key] = 0L
    if (operationCount() != null) metrics["transformed"] = 0L
    val rows = mutableListOf<MethodTransformationReport>()
    val warnings = mutableListOf<String>()
    var rejectedClasses = 0L
    for (original in context.classes.values.toList()) {
      val candidate = ClassNode().also { original.accept(it) }
      val pending = linkedMapOf<String, ClassNode>()
      val sandbox = object : ObfuscationContext by context {
        override val classes = mapOf(candidate.name to candidate)
        override fun findClass(internalName: String) = when (internalName) {
          candidate.name -> candidate
          else -> pending[internalName] ?: context.findClass(internalName)
        }
        override fun hasClass(internalName: String) = findClass(internalName) != null
        override fun putClass(node: ClassNode) {
          // A budgeted body pass edits the candidate IN PLACE (it is exposed via `classes`/
          // `findClass`); putClass is for injecting NEW helper classes only. Re-putting the same
          // candidate object is a harmless no-op, but a DIFFERENT node under the candidate's name
          // would be saved on acceptance (pending overwrites the candidate) WITHOUT ever being
          // measured by the budget loop, which measures `candidate`. Reject that so the budget can
          // never be bypassed by replacing the class instead of editing it.
          if (node === candidate) return
          require(node.name != candidate.name) {
            "A budgeted body pass must edit the candidate ${candidate.name} in place, not replace it " +
              "via putClass; putClass is for injecting new helper classes only."
          }
          pending[node.name] = node
        }
        override operator fun plusAssign(node: ClassNode) { putClass(node) }
        override operator fun plusAssign(entry: ResourceEntry) { putResource(entry) }
        override fun removeClass(internalName: String): ClassNode =
          throw UnsupportedOperationException("Budgeted body passes cannot remove classes")
        override fun putResource(entry: ResourceEntry) =
          throw UnsupportedOperationException("Budgeted body passes cannot change resources")
        override fun removeResource(name: String): ResourceEntry =
          throw UnsupportedOperationException("Budgeted body passes cannot change resources")
      }
      val before = original.methods.associateBy { it.name + it.desc }
      delegate.transform(sandbox)
      val classMetrics = delegate.report()
      val count = operationCount()
      val sizes = candidate.methods.associateWith(MethodSize::of)
      var rejection: String? = null
      for ((method, after) in sizes) {
        val old = before[method.name + method.desc]
        val input = old?.let(MethodSize::of) ?: MethodSize(0, 0, 0)
        val identity = context.transformationInputs.methodIdentity(candidate, method)
        val base = baseline[identity] ?: input
        val budget = context.transformationPolicy.budget(candidate, method)
        val reason = when {
          after.bytes > budget.maxOutputCodeBytes -> "budget:output-code-bytes:$identity"
          (old != null || method.access and Opcodes.ACC_SYNTHETIC == 0) && budget.maxAddedInstructions != null && after.instructions.toLong() - base.instructions > budget.maxAddedInstructions!! ->
            "budget:added-instructions:$identity"
          old != null && budget.maxGrowthPercent != null && after.instructions.toLong() * 100 > maxOf(
            maxOf(1, base.instructions).toLong() * budget.maxGrowthPercent!!,
            (base.instructions.toLong() + budget.growthAllowanceInstructions) * 100,
          ) ->
            "budget:growth-percent:$identity"
          else -> null
        }
        // Unchanged pre-existing methods do not make a class with no candidate edits fail.
        if (reason != null && (old == null || !sameCode(old, method))) { rejection = reason; break }
      }
      val helpers = pending.values.filter { it.name != candidate.name }
      val helperSizes = helpers.associateWith { owner -> owner.methods.associateWith(MethodSize::of) }
      // Injected classes have no original-body growth baseline, but their code-size policy still applies.
      if (rejection == null) for ((owner, methods) in helperSizes) {
        val overLimit = methods.entries.firstOrNull { (method, size) ->
          size.bytes > context.transformationPolicy.budget(owner, method).maxOutputCodeBytes
        }
        if (overLimit != null) {
          rejection = "budget:generated-code-bytes:${context.transformationInputs.methodIdentity(owner, overLimit.key)}"
          break
        }
      }
      if (rejection == null) try {
        for (node in listOf(candidate) + pending.values) ClassWriter(0).also { node.accept(it) }.toByteArray()
      } catch (_: ClassTooLargeException) {
        rejection = "classfile:constant-pool-limit"
      } catch (_: MethodTooLargeException) {
        rejection = "classfile:method-code-limit"
      }
      if (rejection == null) {
        // Post-transform verification gate: data-flow-verify every method this pass changed (and
        // all injected helpers), recomputing maxs so an understated maxStack is corrected rather
        // than flagged. A genuinely invalid transform (stack imbalance, bad operands, an illegal
        // instruction sequence) is rejected and rolled back here with a diagnostic, instead of
        // reaching the final writer or the consumer's JVM. BasicVerifier is hierarchy-agnostic, so
        // it needs no classpath and never falsely rejects an application reference type.
        fun verifiable(m: MethodNode) = m.instructions.size() > 0 &&
          m.access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) == 0 &&
          m.instructions.toArray().none { it.opcode == Opcodes.JSR || it.opcode == Opcodes.RET }
        val changedMethods = candidate.methods.filter { m ->
          verifiable(m) && before[m.name + m.desc].let { it == null || !sameCode(it, m) }
        }.map { candidate to it }
        val helperMethods = helpers.flatMap { owner -> owner.methods.filter(::verifiable).map { owner to it } }
        val invalid = (changedMethods + helperMethods).firstOrNull { (owner, method) ->
          runCatching { Analyzer(BasicVerifier()).analyzeAndComputeMaxs(owner.name, method) }.isFailure
        }
        if (invalid != null) {
          val (owner, method) = invalid
          rejection = "verify:invalid-bytecode:${context.transformationInputs.methodIdentity(owner, method)}"
        }
      }
      val accepted = rejection == null
      if (accepted) {
        context.putClass(candidate)
        pending.values.forEach(context::putClass)
        for ((key, value) in classMetrics.metrics) if (key != "transformed" || count == null) metrics[key] = (metrics[key] ?: 0) + value
        if (count != null) metrics["transformed"] = (metrics["transformed"] ?: 0) + count
      } else rejectedClasses++
      warnings += classMetrics.warnings
      if (detailed) for (method in candidate.methods) {
        val old = before[method.name + method.desc]
        val input = old?.let(MethodSize::of) ?: MethodSize(0, 0, 0)
        val output = if (accepted) sizes.getValue(method) else input
        val changed = old == null || !sameCode(old, method)
        val denied = context.transformationPolicy.exclusionReason(candidate, method, feature)
        rows += MethodTransformationReport(
          context.transformationInputs.methodIdentity(candidate, method),
          if (changed && !accepted) "rejected" else if (changed) "applied" else "skipped",
          if (changed && !accepted) "class-rollback:$rejection" else if (changed) if (old == null) "generated-helper-or-initializer" else "transformed"
          else denied ?: delegate.skipReason(context, candidate, method) ?: "no-eligible-instructions-or-unsupported",
          input.instructions, output.instructions, input.branches, output.branches, input.bytes, output.bytes,
          growthPercent(input.instructions, output.instructions),
          context.transformationPolicy.budget(candidate, method),
        )
      }
      if (detailed) for ((owner, methods) in helperSizes) for ((method, size) in methods) {
        val output = if (accepted) size else MethodSize(0, 0, 0)
        rows += MethodTransformationReport(
          context.transformationInputs.methodIdentity(owner, method),
          if (accepted) "applied" else "rejected",
          if (accepted) "generated-helper-class" else "class-rollback:$rejection",
          0, output.instructions, 0, output.branches, 0, output.bytes,
          growthPercent(0, output.instructions),
          context.transformationPolicy.budget(owner, method),
        )
      }
    }
    if (rejectedClasses > 0) warnings += "$id rolled back $rejectedClasses classes due to structural or class-file budgets; transformationReport contains per-method reasons"
    metrics["budgetRejectedClasses"] = rejectedClasses
    result = TransformerReport(id, metrics, warnings.distinct(), rows)
  }

  /** Output instructions as a percentage of input instructions; -1 when there is no input body. */
  private fun growthPercent(input: Int, output: Int): Int =
    if (input > 0) (output.toLong() * 100 / input).toInt() else -1

  private fun sameCode(a: MethodNode, b: MethodNode): Boolean {
    fun bytes(method: MethodNode): ByteArray = ClassWriter(0).also { writer ->
      writer.visit(52, 1, "comparison/Owner", null, "java/lang/Object", null)
      method.accept(writer)
      writer.visitEnd()
    }.toByteArray()
    return try {
      bytes(a).contentEquals(bytes(b))
    } catch (_: MethodTooLargeException) {
      false
    } catch (_: ClassTooLargeException) {
      false
    }
  }
}
