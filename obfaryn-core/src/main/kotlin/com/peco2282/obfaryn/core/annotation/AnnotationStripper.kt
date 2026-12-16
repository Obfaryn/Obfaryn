package com.peco2282.obfaryn.core.annotation

import com.peco2282.obfaryn.api.annotation.ObfuscationAnnotationPolicy as Policy
import org.objectweb.asm.tree.ClassNode

/**
 * Removes build-time policy annotations from the output so they do not ride through to the shipped
 * artifact.
 *
 * Obfaryn's own annotations (`com.peco2282.obfaryn.annotations.*`) are `BINARY`-retained: nothing
 * reads them at runtime, yet they stay visible to `javap`/decompilers. `@Protection(STRONG)` and the
 * like effectively map the methods the author considered sensitive, so by default they are stripped.
 * This also removes the `@ObfuscationBundle` meta and the bundle declarations' carried policy
 * annotations once expansion ([AnnotationBundleExpander]) and resolution have consumed them.
 *
 * The removal is the final mutation before writing, after every pass and policy query has read the
 * annotations. It is metadata-only and never changes stack/frame shape.
 *
 * Which descriptors are removed is a per-descriptor decision resolved by a specificity ladder
 * (highest first): the user keep list (always kept) and strip list, then contributed strip sets
 * (bundle, platform), then the coarse keep-all toggle for Obfaryn's own group, then the core default
 * (Obfaryn's own group is stripped). Anything no source mentions — ordinary user annotations — is left
 * untouched.
 */
object AnnotationStripper {
  /** Normalizes a fully-qualified class name or a descriptor to a descriptor `Lx/y/Z;`. */
  fun descriptor(value: String): String {
    val v = value.trim()
    return if (v.length > 2 && v[0] == 'L' && v.last() == ';') v
    else "L" + v.trim('.').replace('.', '/') + ";"
  }

  /**
   * Builds the per-descriptor strip predicate from the resolution ladder.
   *
   * @throws IllegalArgumentException if a descriptor appears in both [keepAnnotations] and [stripAnnotations].
   */
  fun decider(
    keepObfuscationAnnotations: Boolean,
    keepAnnotations: List<String>,
    stripAnnotations: List<String>,
    platformStrip: Set<String> = emptySet(),
    bundleStrip: Set<String> = emptySet(),
  ): (String) -> Boolean {
    val keep = keepAnnotations.mapTo(HashSet()) { descriptor(it) }
    val strip = stripAnnotations.mapTo(HashSet()) { descriptor(it) }
    val overlap = keep intersect strip
    require(overlap.isEmpty()) {
      "Annotation listed in both keepAnnotations and stripAnnotations: ${overlap.joinToString()}"
    }
    return { desc ->
      when {
        desc in keep -> false                                             // tier 1: explicit keep wins
        desc in strip -> true                                             // tier 1: explicit strip
        desc in bundleStrip -> true                                       // tier 2
        desc in platformStrip -> true                                     // tier 3
        desc.startsWith(Policy.ANNOTATION_DESCRIPTOR_PREFIX) ->
          !keepObfuscationAnnotations                                     // tier 4 keep-all / tier 5 core default
        else -> false                                                     // untouched
      }
    }
  }

  /** Removes annotations matching [strip] from every class, method and field in [classes]. */
  fun strip(classes: Collection<ClassNode>, strip: (String) -> Boolean) {
    for (owner in classes) {
      owner.visibleAnnotations?.removeIf { strip(it.desc) }
      owner.invisibleAnnotations?.removeIf { strip(it.desc) }
      for (method in owner.methods) {
        method.visibleAnnotations?.removeIf { strip(it.desc) }
        method.invisibleAnnotations?.removeIf { strip(it.desc) }
      }
      for (field in owner.fields) {
        field.visibleAnnotations?.removeIf { strip(it.desc) }
        field.invisibleAnnotations?.removeIf { strip(it.desc) }
      }
    }
  }
}
