package com.peco2282.obfaryn.core

/**
 * The subset of obfuscation settings a built-in profile adjusts, as a typed, surface-neutral bundle.
 *
 * A profile is a *baseline*, not a lock: it sets the fields it names and leaves the rest at the tool
 * default. Every field is nullable; `null` means "do not touch", so later explicit configuration —
 * a CLI flag after `--profile`, or a line after `profile = "..."` in the Gradle DSL — always wins.
 *
 * This type is the single source of truth for the built-in profiles. Each surface owns a thin
 * adapter: the Gradle plugin applies a [ProfileSettings] onto its extension properties, and the CLI
 * renders one to the equivalent long options (expanded before parsing, so explicit flags override).
 * Both adapters only transliterate the fields below; the intent lives here.
 */
data class ProfileSettings(
  val protection: String? = null,
  val stringEncryption: Boolean? = null,
  val numberObfuscation: Boolean? = null,
  val integerArithmetic: Boolean? = null,
  val callIndirection: Boolean? = null,
  val controlFlowMode: String? = null,
  val renameClasses: Boolean? = null,
  val renameMethods: Boolean? = null,
  val renameFields: Boolean? = null,
  val flattenPackages: Boolean? = null,
  val stripKotlinMetadata: Boolean? = null,
  val stripParameterNames: Boolean? = null,
  val stripDataClassToString: Boolean? = null,
  val verifyOutput: Boolean? = null,
)

/**
 * Built-in named bundles of recommended defaults, shared by the CLI (`--profile NAME`, `list-profiles`)
 * and the Gradle plugin (`profile = "..."`). Names are matched case-insensitively against [builtIn].
 *
 * A profile only bundles knobs that already mean something on their own; it adds no transformation
 * behavior. Custom profiles are a surface concern: the Gradle plugin offers `registerProfile`, and
 * the CLI composes its own via `--preset`.
 */
object Profiles {
  /** Built-in profiles, keyed by lower-case name, in increasing strength. */
  val builtIn: Map<String, ProfileSettings> = linkedMapOf(
    // Literal hiding only: string/number obfuscation, no renaming or structural change. The lowest
    // risk and the easiest to debug; it changes no names and no control flow.
    "minimal" to ProfileSettings(
      protection = "standard",
      stringEncryption = true,
      numberObfuscation = true,
      integerArithmetic = false,
      callIndirection = false,
      controlFlowMode = "none",
      renameClasses = false,
      renameMethods = false,
      renameFields = false,
      flattenPackages = false,
    ),
    // A sensible all-round default: rename plus literal and integer-arithmetic obfuscation at the
    // standard level, with output verification on. No control flow or call indirection, so it stays
    // broadly compatible.
    "balanced" to ProfileSettings(
      protection = "standard",
      stringEncryption = true,
      numberObfuscation = true,
      integerArithmetic = true,
      callIndirection = false,
      controlFlowMode = "inherit",
      renameClasses = true,
      renameMethods = true,
      renameFields = true,
      verifyOutput = true,
    ),
    // Maximum analysis cost from the OSS passes: strong protection with keyed switch dispatch, call
    // indirection and integer arithmetic on top of renaming and literal obfuscation. Also strips the
    // readability evidence a decompiler reads for free — Kotlin metadata and the names baked into
    // Intrinsics null checks and data-class toString(). More likely to stress a fragile input or to
    // break Keep-dependent reflection/serialization, so output verification stays on; test the
    // result in the real runtime.
    "aggressive" to ProfileSettings(
      protection = "strong",
      stringEncryption = true,
      numberObfuscation = true,
      integerArithmetic = true,
      callIndirection = true,
      controlFlowMode = "dispatch",
      renameClasses = true,
      renameMethods = true,
      renameFields = true,
      stripKotlinMetadata = true,
      stripParameterNames = true,
      stripDataClassToString = true,
      verifyOutput = true,
    ),
  )

  /** A one-line summary of each named field of [settings], for `list-profiles` and diagnostics. */
  fun describe(settings: ProfileSettings): String = buildList {
    settings.protection?.let { add("protection=$it") }
    settings.controlFlowMode?.let { add("control-flow=$it") }
    settings.stringEncryption?.let { add("strings=$it") }
    settings.numberObfuscation?.let { add("numbers=$it") }
    settings.integerArithmetic?.let { add("integer-arithmetic=$it") }
    settings.callIndirection?.let { add("call-indirection=$it") }
    settings.renameClasses?.let { add("rename-classes=$it") }
    settings.renameMethods?.let { add("rename-methods=$it") }
    settings.renameFields?.let { add("rename-fields=$it") }
    settings.flattenPackages?.let { add("flatten-packages=$it") }
    settings.stripKotlinMetadata?.let { add("strip-kotlin-metadata=$it") }
    settings.stripParameterNames?.let { add("strip-parameter-names=$it") }
    settings.stripDataClassToString?.let { add("strip-data-class-tostring=$it") }
    settings.verifyOutput?.let { add("verify-output=$it") }
  }.joinToString(", ")
}
