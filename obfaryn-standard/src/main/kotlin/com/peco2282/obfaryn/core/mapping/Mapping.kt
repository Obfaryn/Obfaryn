package com.peco2282.obfaryn.core.mapping

import com.peco2282.obfaryn.api.transformer.MappingFormat
import java.nio.file.Path
import kotlin.io.path.readText

/** A renamed member with its original internal [owner], [name], and JVM [descriptor]. */
data class MappedMember(val owner: String, val name: String, val descriptor: String, val obfuscatedName: String)

/**
 * Parsed class and descriptor-aware member mappings emitted by the built-in renamer.
 * Class keys and values use JVM internal names. Member descriptors and owners describe the
 * original program; only [MappedMember.obfuscatedName] records the replacement member name.
 * Reverse stack-frame lookup uses class/method names only, not source locations or descriptors.
 */
class Mapping private constructor(
  val classes: Map<String, String>,
  val methods: List<MappedMember>,
  val fields: List<MappedMember>,
) {
  private val originalClassByObfuscated = classes.entries.associate { it.value to it.key }
  private val methodByObfuscated = methods.groupBy { (classes[it.owner] ?: it.owner) to it.obfuscatedName }

  /** Looks up an internal class name, returning [obfuscated] unchanged if it is not mapped. */
  fun originalClass(obfuscated: String): String = originalClassByObfuscated[obfuscated] ?: obfuscated

  /**
   * Accepts a dotted or internal class name. A stack frame lacks a descriptor, so lookup succeeds
   * only if all matching entries agree on one original method name; otherwise the input is retained.
   */
  fun originalMethod(obfuscatedClass: String, obfuscatedMethod: String): String {
    val candidates = methodByObfuscated[obfuscatedClass.replace('.', '/') to obfuscatedMethod].orEmpty()
      .map { it.name }.distinct()
    return candidates.singleOrNull() ?: obfuscatedMethod
  }

  /**
   * Rewrites a stack trace so every obfuscated class and unambiguous method name that this mapping
   * knows is replaced by its original name. Two kinds of line are recognised:
   *
   * - frames, `at [loader//|module/]owner.method(location)`: the owner class and the method;
   * - exception headers, `[Exception in thread "t" ][Caused by: |Suppressed: ]Class[: message]`: the
   *   exception class (only when the mapping knows it, so ordinary log lines are left alone).
   *
   * Locations, line numbers, messages and surrounding text are preserved; class names that appear
   * inside a free-text exception message are not touched, and stripped debug information cannot be
   * reconstructed. A method whose obfuscated name maps to several original names is kept as is,
   * because a frame carries no descriptor. Anything outside these patterns is left untouched.
   */
  fun deobfuscateStacktrace(text: String): String {
    val withFrames = FRAME.replace(text) { match ->
      val owner = match.groupValues[3]
      val original = originalClass(owner.replace('.', '/')).replace('/', '.')
      val method = originalMethod(owner, match.groupValues[4])
      "${match.groupValues[1]}${match.groupValues[2]}$original.$method${match.groupValues[5]}"
    }
    return HEADER.replace(withFrames) { match ->
      val name = match.groupValues[2]
      val internal = name.replace('.', '/')
      val original = originalClassByObfuscated[internal]
      if (original == null) match.value
      else "${match.groupValues[1]}${original.replace('/', '.')}${match.groupValues[3]}"
    }
  }

  companion object {
    // `at`, then an optional class-loader (`app//`) or module (`java.base/`) prefix, owner, method, location.
    private val FRAME = Regex("(?m)(\\bat\\s+)((?:[\\w.$@-]+/+)?)([\\w$.]+)\\.([\\w$<>-]+)(\\([^\\r\\n]*?\\))")
    // An exception line: optional thread prefix, optional cause/suppressed marker, the class, then ': message' or the end.
    private val HEADER = Regex("(?m)^(\\s*(?:Exception in thread \"[^\"\\r\\n]*\" )?(?:(?:Caused by|Suppressed): )?)([\\w$]+(?:\\.[\\w$]+)*)(?=:|\\s*$)(.*)$")

    /** Reads UTF-8 mapping text from [path] and delegates to [parse]. */
    fun read(path: Path): Mapping = parse(path.readText())

    /**
     * Parses mapping text via [MappingFormat] (the shared format authority) and builds the
     * reverse-lookup view used for de-obfuscation. Package and provenance entries are accepted and
     * ignored here, since stack-frame recovery uses only class and member names.
     *
     * @throws IllegalArgumentException If a line lacks the required mapping structure.
     */
    fun parse(text: String): Mapping {
      val model = MappingFormat.parse(text)
      return Mapping(
        LinkedHashMap(model.classes),
        model.methods.map { (key, obfuscated) -> MappedMember(key.owner, key.name, key.desc, obfuscated) },
        model.fields.map { (key, obfuscated) -> MappedMember(key.owner, key.name, key.desc, obfuscated) },
      )
    }
  }
}
