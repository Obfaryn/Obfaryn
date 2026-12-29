package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.annotation.ObfuscationAnnotationPolicy
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodNode

/**
 * Warns when `@HotPath` exempts application code that still carries high-value literals.
 *
 * `@HotPath` suppresses *all* runtime body obfuscation (strings, numbers, control flow,
 * virtualization) so a latency-sensitive method keeps its original bytecode. The cost is that any
 * string or numeric secret inside that code ships in plaintext: a durability review of the sample
 * licensing platform recovered a CRC polynomial, a SplitMix64 schedule and a Base32 alphabet
 * verbatim from `@HotPath` utilities, identical under OSS and Pro, because the annotation is a
 * blanket opt-out.
 *
 * This is a build-time diagnostic only -- it changes no bytecode. It reports, per application class,
 * how many string literals and non-trivial numeric constants a `@HotPath` exemption leaves
 * unobfuscated, so the author can decide whether that trade-off is acceptable or move the secret off
 * the hot path. It fires only for a literal kind whose global pass is actually enabled (there is no
 * leak to warn about when string or number obfuscation is off for the whole run).
 */
/** One `@HotPath` class's plaintext-constant leak: the [owner]'s internal name and the warning [message]. */
internal data class HotPathLeak(val owner: String, val message: String)

internal object HotPathLeakScanner {
  /** Shorter strings (keys, single words) are rarely worth flagging; longer ones usually are. */
  private const val MIN_STRING_LENGTH = 4

  /** Ints that fit a byte are almost always indices/flags; larger magnitudes are the interesting ones. */
  private const val TRIVIAL_INT_MAGNITUDE = 256

  fun scan(
    context: ObfuscationContext,
    applicationRoots: List<String>,
    strings: Boolean,
    numbers: Boolean,
  ): List<HotPathLeak> {
    if (!strings && !numbers) return emptyList()
    val leaks = mutableListOf<HotPathLeak>()
    for (node in context.classes.values) {
      if (applicationRoots.isNotEmpty() && applicationRoots.none { node.name.startsWith("$it/") }) continue
      val classHotPath = ObfuscationAnnotationPolicy.has(node, ObfuscationAnnotationPolicy.HOT_PATH)

      var stringCount = 0
      var numberCount = 0
      var stringSample: String? = null
      var numberSample: String? = null

      // Constant fields of a @HotPath class keep their ConstantValue (constant-field extraction is a
      // body pass, so it is suppressed too) and surface verbatim through a decompiler.
      if (classHotPath) {
        for (field in node.fields) {
          val value = field.value ?: continue
          if (field.access and (Opcodes.ACC_STATIC or Opcodes.ACC_FINAL) !=
            (Opcodes.ACC_STATIC or Opcodes.ACC_FINAL)) continue
          when (value) {
            is String -> if (strings && value.length >= MIN_STRING_LENGTH) {
              stringCount++; stringSample = stringSample ?: value
            }
            is Int -> if (numbers && Math.abs(value) >= TRIVIAL_INT_MAGNITUDE) {
              numberCount++; numberSample = numberSample ?: value.toString()
            }
            is Long, is Float, is Double -> if (numbers) {
              numberCount++; numberSample = numberSample ?: value.toString()
            }
          }
        }
      }

      for (method in node.methods) {
        if (!hotPathExempt(node, method, classHotPath)) continue
        for (insn in method.instructions) {
          when (insn) {
            is LdcInsnNode -> when (val cst = insn.cst) {
              is String -> if (strings && cst.length >= MIN_STRING_LENGTH) {
                stringCount++; stringSample = stringSample ?: cst
              }
              is Int -> if (numbers && Math.abs(cst) >= TRIVIAL_INT_MAGNITUDE) {
                numberCount++; numberSample = numberSample ?: cst.toString()
              }
              is Long, is Float, is Double -> if (numbers) {
                numberCount++; numberSample = numberSample ?: cst.toString()
              }
            }
            is IntInsnNode -> if (numbers && insn.opcode == Opcodes.SIPUSH &&
              Math.abs(insn.operand) >= TRIVIAL_INT_MAGNITUDE) {
              numberCount++; numberSample = numberSample ?: insn.operand.toString()
            }
          }
        }
      }

      if (stringCount == 0 && numberCount == 0) continue
      leaks += HotPathLeak(node.name, format(node.name, stringCount, numberCount, stringSample, numberSample))
    }
    return leaks
  }

  /** Whether [method]'s body obfuscation is suppressed specifically by `@HotPath` (not NoObfuscation/RenameOnly). */
  private fun hotPathExempt(owner: ClassNode, method: MethodNode, classHotPath: Boolean): Boolean {
    if (ObfuscationAnnotationPolicy.has(method, ObfuscationAnnotationPolicy.HOT_PATH)) return true
    if (!classHotPath) return false
    // A method-level @Virtualize overrides the class @HotPath, so that method is not exempt.
    return !ObfuscationAnnotationPolicy.has(method, ObfuscationAnnotationPolicy.VIRTUALIZE)
  }

  private fun format(owner: String, strings: Int, numbers: Int, stringSample: String?, numberSample: String?): String {
    val parts = mutableListOf<String>()
    if (strings > 0) parts += "$strings string literal${plural(strings)}"
    if (numbers > 0) parts += "$numbers numeric constant${plural(numbers)}"
    val samples = listOfNotNull(
      stringSample?.let { "\"${truncate(it)}\"" },
      numberSample,
    )
    val eg = if (samples.isEmpty()) "" else " (e.g. ${samples.joinToString(", ")})"
    return "@HotPath exempts ${owner.replace('/', '.')} from body obfuscation; it carries " +
      "${parts.joinToString(" and ")} in plaintext$eg. Drop @HotPath from the members that hold " +
      "high-value secrets, or move those secrets off the hot path."
  }

  private fun plural(n: Int) = if (n == 1) "" else "s"

  private fun truncate(value: String): String {
    val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
    return if (escaped.length <= 24) escaped else escaped.substring(0, 24) + "..."
  }
}
