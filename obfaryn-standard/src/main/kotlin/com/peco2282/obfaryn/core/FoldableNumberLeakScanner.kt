package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.annotation.ObfuscationAnnotationPolicy
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodNode

/**
 * Warns when number obfuscation leaves high-value numeric constants recoverable by **constant
 * folding**.
 *
 * The default number strategy replaces a literal with a reversible expression whose operands are all
 * compile-time constants (for example `Long.reverseBytes(Long.rotateRight(encoded, n))`). Because the
 * whole expression is a pure function of constants, a value-propagating decompiler folds it straight
 * back to the original: a durability review of the sample licensing platform recovered the signature
 * salt, a key-schedule prime and the HMAC pads this way, and the salt leaked **even in a `@Virtualize`
 * class**, because a constructor and a class initializer are structurally ineligible for
 * virtualization, so their inlined constants fall back to this foldable scheme.
 *
 * This is a build-time diagnostic only; it changes no bytecode. It fires once per run, and only when
 * the active number strategy is not fold-resistant and the values are not externalized — the host
 * passes those two facts in. The remedy it points to is `--externalize-numbers` (store the value in a
 * resource read at run time, so there is no constant to fold) or a fold-resistant strategy such as a
 * Pro provider's keyed decode. `@HotPath` constants are a separate, blanket-plaintext case reported
 * by [HotPathLeakScanner]; this scanner deliberately skips exempt methods so the two do not overlap.
 */
internal object FoldableNumberLeakScanner {
  /** Ints that fit a byte are almost always indices/flags; larger magnitudes are the interesting ones. */
  private const val TRIVIAL_INT_MAGNITUDE = 256

  /** How many example class names to name in the one advisory before summarising the rest as "and N more". */
  private const val MAX_EXAMPLE_OWNERS = 3

  /**
   * One run's finding. [owners] is every application class whose foldable-eligible code carries a
   * high-value numeric constant; [virtualizeInitOwners] is the subset whose constant sits in the
   * constructor or class initializer of a `@Virtualize` class (the false-sense-of-VM-protection case);
   * [example] is a sample value, for the message.
   */
  data class Finding(
    val owners: List<String>,
    val virtualizeInitOwners: List<String>,
    val example: String?,
  ) {
    val isEmpty: Boolean get() = owners.isEmpty()
  }

  fun scan(context: ObfuscationContext, applicationRoots: List<String>): Finding {
    val owners = LinkedHashSet<String>()
    val virtualizeInitOwners = LinkedHashSet<String>()
    var example: String? = null
    for (node in context.classes.values) {
      if (applicationRoots.isNotEmpty() && applicationRoots.none { node.name.startsWith("$it/") }) continue
      if (ObfuscationAnnotationPolicy.has(node, ObfuscationAnnotationPolicy.NO_OBFUSCATION)) continue
      val classHotPath = ObfuscationAnnotationPolicy.has(node, ObfuscationAnnotationPolicy.HOT_PATH)
      val classVirtualize = ObfuscationAnnotationPolicy.has(node, ObfuscationAnnotationPolicy.VIRTUALIZE)
      for (method in node.methods) {
        if (!numberObfuscable(node, method, classHotPath)) continue
        var hit = false
        for (insn in method.instructions) {
          val value: Any? = when (insn) {
            is LdcInsnNode -> when (val cst = insn.cst) {
              is Int -> if (Math.abs(cst) >= TRIVIAL_INT_MAGNITUDE) cst else null
              is Long, is Float, is Double -> cst
              else -> null
            }
            is IntInsnNode -> if (insn.opcode == Opcodes.SIPUSH &&
              Math.abs(insn.operand) >= TRIVIAL_INT_MAGNITUDE) insn.operand else null
            else -> null
          } ?: continue
          hit = true
          if (example == null) example = value.toString()
          if (classVirtualize && (method.name == "<init>" || method.name == "<clinit>")) {
            virtualizeInitOwners += node.name
          }
        }
        if (hit) owners += node.name
      }
    }
    return Finding(owners.toList(), virtualizeInitOwners.toList(), example)
  }

  /** The one advisory for a non-empty [finding], with class names in dotted form. */
  fun message(finding: Finding): String {
    val names = finding.owners.map { it.replace('/', '.') }
    val shown = names.take(MAX_EXAMPLE_OWNERS).joinToString(", ")
    val more = names.size - MAX_EXAMPLE_OWNERS
    val where = if (more > 0) "$shown and $more more" else shown
    val sb = StringBuilder(
      "Number obfuscation is using a constant-foldable scheme: ${names.size} application class(es) " +
        "carry high-value numeric constants (salts, keys, thresholds) a value-propagating decompiler " +
        "can recover by constant folding (e.g. ${finding.example}). Affected: $where. " +
        "Use --externalize-numbers (stores the value in a resource read at run time) or a fold-resistant " +
        "number strategy to remove them from reconstructed source.")
    if (finding.virtualizeInitOwners.isNotEmpty()) {
      val v = finding.virtualizeInitOwners.map { it.replace('/', '.') }.joinToString(", ")
      sb.append(" Note: a @Virtualize class does not protect its constructor or class initializer " +
        "(both are ineligible for virtualization), so their constants still fold -- affected here: $v.")
    }
    return sb.toString()
  }

  /** Whether number obfuscation would run on [method], i.e. it is not exempt from body passes. */
  private fun numberObfuscable(owner: ClassNode, method: MethodNode, classHotPath: Boolean): Boolean {
    if (ObfuscationAnnotationPolicy.has(method, ObfuscationAnnotationPolicy.NO_OBFUSCATION)) return false
    // @HotPath-exempt methods keep their original bytecode (plaintext), which HotPathLeakScanner covers;
    // a foldable expression only appears where number obfuscation actually runs.
    if (ObfuscationAnnotationPolicy.has(method, ObfuscationAnnotationPolicy.HOT_PATH)) return false
    if (classHotPath && !ObfuscationAnnotationPolicy.has(method, ObfuscationAnnotationPolicy.VIRTUALIZE)) return false
    return true
  }
}
