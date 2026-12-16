package com.peco2282.obfaryn.gradle

/**
 * Named bundles of recommended defaults for the `obfaryn { }` extension, selected with
 * `profile = "..."`.
 *
 * A profile is a baseline, not a lock: it runs the moment `profile` is assigned and sets ordinary
 * extension properties, so **any option set after it wins**. Put `profile = "..."` first in the
 * block and then override specifics. Selecting a profile is optional; without one the extension's
 * own defaults apply.
 *
 * The built-in profiles here are platform-neutral bundles over the OSS protection knobs. A platform
 * provider or a convention plugin supplies platform-specific profiles (for example a Paper bundle)
 * through [ObfarynExtension.registerProfile]; those names are resolved the same way, and a
 * registration must run before the `profile` assignment that uses it.
 */
internal object ObfarynProfiles {
  /** Built-in profiles, keyed by lower-case name. */
  val builtIn: Map<String, (ObfarynExtension) -> Unit> = linkedMapOf(
    // Literal hiding only: string/number obfuscation, no renaming or structural change. The lowest
    // risk and the easiest to debug; it changes no names and no control flow.
    "minimal" to { e ->
      e.protection = "standard"
      e.stringEncryption = true
      e.numberObfuscation = true
      e.integerArithmetic = false
      e.callIndirection = false
      e.controlFlowMode = "none"
      e.rename.classes = false
      e.rename.methods = false
      e.rename.fields = false
      e.flattenPackages = false
    },
    // A sensible all-round default: rename plus literal and integer-arithmetic obfuscation at the
    // standard level, with output verification on. No control flow or call indirection, so it stays
    // broadly compatible.
    "balanced" to { e ->
      e.protection = "standard"
      e.stringEncryption = true
      e.numberObfuscation = true
      e.integerArithmetic = true
      e.callIndirection = false
      e.controlFlowMode = "inherit"
      e.rename.classes = true
      e.rename.methods = true
      e.rename.fields = true
      e.verifyOutput = true
    },
    // Maximum analysis cost from the OSS passes: strong protection with keyed switch dispatch, call
    // indirection and integer arithmetic on top of renaming and literal obfuscation. Also strips the
    // readability evidence a decompiler reads for free — Kotlin metadata and the names baked into
    // Intrinsics null checks. More likely to stress a fragile input or to break Keep-dependent
    // reflection/serialization, so output verification stays on; test the result in the real runtime.
    "aggressive" to { e ->
      e.protection = "strong"
      e.stringEncryption = true
      e.numberObfuscation = true
      e.integerArithmetic = true
      e.callIndirection = true
      e.controlFlowMode = "dispatch"
      e.rename.classes = true
      e.rename.methods = true
      e.rename.fields = true
      e.stripKotlinMetadata = true
      e.stripParameterNames = true
      e.stripDataClassToString = true
      e.verifyOutput = true
    },
  )
}
