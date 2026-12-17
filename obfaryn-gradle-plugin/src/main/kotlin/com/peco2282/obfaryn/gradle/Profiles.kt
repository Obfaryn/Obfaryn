package com.peco2282.obfaryn.gradle

import com.peco2282.obfaryn.core.ProfileSettings
import com.peco2282.obfaryn.core.Profiles

/**
 * Applies a surface-neutral [ProfileSettings] onto this extension, setting only the fields the
 * profile names and leaving the rest untouched. The Gradle-side adapter for the shared built-in
 * profiles; mirrors the CLI's `--profile` expansion so both surfaces behave identically.
 */
internal fun ProfileSettings.applyTo(e: ObfarynExtension) {
  protection?.let { e.protection = it }
  stringEncryption?.let { e.stringEncryption = it }
  numberObfuscation?.let { e.numberObfuscation = it }
  integerArithmetic?.let { e.integerArithmetic = it }
  callIndirection?.let { e.callIndirection = it }
  controlFlowMode?.let { e.controlFlowMode = it }
  renameClasses?.let { e.rename.classes = it }
  renameMethods?.let { e.rename.methods = it }
  renameFields?.let { e.rename.fields = it }
  flattenPackages?.let { e.flattenPackages = it }
  stripKotlinMetadata?.let { e.stripKotlinMetadata = it }
  stripParameterNames?.let { e.stripParameterNames = it }
  stripDataClassToString?.let { e.stripDataClassToString = it }
  verifyOutput?.let { e.verifyOutput = it }
}

/**
 * Named bundles of recommended defaults for the `obfaryn { }` extension, selected with
 * `profile = "..."`.
 *
 * A profile is a baseline, not a lock: it runs the moment `profile` is assigned and sets ordinary
 * extension properties, so **any option set after it wins**. Put `profile = "..."` first in the
 * block and then override specifics. Selecting a profile is optional; without one the extension's
 * own defaults apply.
 *
 * The built-in profiles are defined once in [Profiles] and shared with the CLI, so `--profile` and
 * `profile = "..."` select the same thing. A platform provider or a convention plugin supplies
 * platform-specific profiles (for example a Paper bundle) through [ObfarynExtension.registerProfile];
 * those names are resolved the same way, and a registration must run before the `profile` assignment
 * that uses it.
 */
internal object ObfarynProfiles {
  /** Built-in profiles, keyed by lower-case name; each applies the shared [ProfileSettings]. */
  val builtIn: Map<String, (ObfarynExtension) -> Unit> =
    Profiles.builtIn.mapValues { (_, settings) -> { e: ObfarynExtension -> settings.applyTo(e) } }
}
