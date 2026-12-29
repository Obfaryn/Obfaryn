package com.peco2282.obfaryn.cli

import com.peco2282.obfaryn.api.MapPlatformOptions
import com.peco2282.obfaryn.core.ObfuscationConfig
import com.peco2282.obfaryn.core.ProfileSettings
import com.peco2282.obfaryn.core.Profiles
import com.peco2282.obfaryn.core.ChainedKeys
import com.peco2282.obfaryn.core.IntegrityKeyBinding
import com.peco2282.obfaryn.core.KotlinMetadataMode
import com.peco2282.obfaryn.core.ProtectionLevel
import com.peco2282.obfaryn.core.Obfuscator
import com.peco2282.obfaryn.core.io.ArtifactPaths
import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.protection.ProtectionRule
import com.peco2282.obfaryn.api.protection.TransformationBudget
import com.peco2282.obfaryn.core.ExtensionListing
import com.peco2282.obfaryn.core.TransformationPackages
import com.peco2282.obfaryn.core.mapping.Mapping
import com.peco2282.obfaryn.core.platform.Platforms
import com.peco2282.obfaryn.core.transformer.VirtualizationSelectionMode
import com.peco2282.obfaryn.core.withExtensionClassLoader
import com.peco2282.obfaryn.standard.StandardPackage
import picocli.AutoComplete
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters
import picocli.CommandLine.Spec
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Model.UsageMessageSpec
import java.io.PrintWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale
import java.util.concurrent.Callable
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.system.exitProcess

fun main(args: Array<String>) {
  val status = runCli(args)
  if (status != 0) exitProcess(status)
}

/** Project-local, then user-global, preset directories searched when no `--preset-dir` is given. */
internal fun defaultPresetDirs(): List<Path> =
  listOf(Paths.get(".obfaryn", "presets"), Paths.get(System.getProperty("user.home"), ".obfaryn", "presets"))

private val presetNamePattern = Regex("[A-Za-z0-9][A-Za-z0-9_.-]*")

/** Resolves [name] to `<dir>/<name>.args` in the first of [dirs] that contains it, or null. */
internal fun resolvePreset(name: String, dirs: List<Path>): Path? {
  require(presetNamePattern.matches(name)) { "Invalid preset name: $name (use letters, digits, '-', '_' or '.', no path separators)" }
  return dirs.map { it.resolve("$name.args") }.firstOrNull(Files::isRegularFile)
}

/**
 * Expands every `--preset NAME` into Picocli's own `@<file>` argument-file syntax, resolving `NAME`
 * against `--preset-dir` directories (collected first, highest priority, in the order given) and then
 * [defaultPresetDirs]. Both `--preset` and `--preset-dir` are consumed here and never reach Picocli;
 * this is a textual preprocessing step, the same as `@file` itself, not a parsed CLI option. A no-op
 * when `list-presets` is one of [args]: that subcommand parses its own `--preset-dir` normally,
 * to scan rather than apply presets.
 *
 * @throws IllegalArgumentException If a name is unsafe or no directory contains `<name>.args`.
 */
internal fun expandPresets(args: Array<String>): Array<String> {
  // list-presets and save-preset parse --preset-dir themselves, so do not consume it for them.
  if ("list-presets" in args || "save-preset" in args) return args
  val presetDirs = mutableListOf<Path>()
  var i = 0
  while (i < args.size) {
    if (args[i] == "--preset-dir" && i + 1 < args.size) presetDirs.add(Paths.get(args[i + 1]))
    i++
  }
  val searchDirs = presetDirs + defaultPresetDirs()
  val expanded = mutableListOf<String>()
  i = 0
  while (i < args.size) {
    when {
      args[i] == "--preset-dir" && i + 1 < args.size -> i += 2
      args[i] == "--preset" && i + 1 < args.size -> {
        val name = args[i + 1]
        val file = resolvePreset(name, searchDirs)
          ?: throw IllegalArgumentException(
            "Unknown preset: $name (searched ${searchDirs.joinToString(", ")}; create <dir>/$name.args)")
        expanded += "@$file"
        i += 2
      }
      else -> { expanded += args[i]; i++ }
    }
  }
  return expanded.toTypedArray()
}

/**
 * Renders a built-in [ProfileSettings] to the equivalent `obfuscate` long options. Only settings that
 * differ from a CLI default emit a flag (the CLI has no positive form for a `--no-*` default-on knob),
 * so a profile is a baseline the explicit flags after it override, exactly like `--preset` and `@file`.
 */
internal fun ProfileSettings.toProfileArgs(): List<String> = buildList {
  protection?.let { add("--protection"); add(it) }
  controlFlowMode?.let { add("--control-flow-mode"); add(it) }
  if (stringEncryption == false) add("--no-string-encryption")
  if (numberObfuscation == false) add("--no-number-obfuscation")
  if (integerArithmetic == true) add("--integer-arithmetic")
  if (callIndirection == true) add("--call-indirection")
  if (renameClasses == false) add("--no-rename-classes")
  if (renameMethods == false) add("--no-rename-methods")
  if (renameFields == false) add("--no-rename-fields")
  if (flattenPackages == true) add("--flatten-packages")
  if (stripKotlinMetadata == true) add("--strip-kotlin-metadata")
  if (stripParameterNames == true) add("--strip-parameter-names")
  if (stripDataClassToString == true) add("--strip-data-class-tostring")
  if (verifyOutput == true) add("--verify-output")
}

/**
 * Expands every `--profile NAME` into the built-in profile's `obfuscate` options in place, so a
 * profile is a baseline the explicit flags after it override. Consumed before parsing, the same as
 * `--preset`/`@file`; built-in only (compose custom bundles with `--preset`). A no-op when
 * `list-profiles` is one of [args]. [Profiles.builtIn] is the single source shared with Gradle.
 *
 * @throws IllegalArgumentException If a name is not a built-in profile.
 */
internal fun expandProfiles(args: Array<String>): Array<String> {
  if ("list-profiles" in args) return args
  if (args.none { it == "--profile" }) return args
  val expanded = mutableListOf<String>()
  var i = 0
  while (i < args.size) {
    if (args[i] == "--profile" && i + 1 < args.size) {
      val name = args[i + 1]
      val settings = Profiles.builtIn[name.trim().lowercase(Locale.ROOT)]
        ?: throw IllegalArgumentException(
          "Unknown profile: $name (built-in: ${Profiles.builtIn.keys.joinToString(", ")}; " +
            "compose a custom bundle with --preset)")
      expanded += settings.toProfileArgs()
      i += 2
    } else {
      expanded += args[i]; i++
    }
  }
  return expanded.toTypedArray()
}

/** Prints the full cause chain and stack trace of [throwable] to [writer], one frame per line. */
private fun printStackTrace(throwable: Throwable, writer: PrintWriter) {
  var cause: Throwable? = throwable
  var prefix = ""
  while (cause != null) {
    writer.println("$prefix${cause.javaClass.name}: ${cause.message}")
    cause.stackTrace.forEach { writer.println("\tat $it") }
    cause = cause.cause
    prefix = "Caused by: "
  }
}

fun runCli(
  args: Array<String>,
  out: PrintWriter = PrintWriter(System.out, true),
  err: PrintWriter = PrintWriter(System.err, true),
): Int {
  // Not an ordinary option: consumed here, like --preset/--preset-dir, so it works uniformly
  // across preset-expansion failures and ordinary command failures alike.
  val stacktrace = "--stacktrace" in args
  val withoutStacktrace = if (stacktrace) args.filter { it != "--stacktrace" }.toTypedArray() else args
  val expanded = try {
    // Profiles expand first so a later --preset or explicit flag (preserved in position) still wins.
    expandPresets(expandProfiles(withoutStacktrace))
  } catch (e: IllegalArgumentException) {
    err.println("Error: ${e.message}")
    if (stacktrace) printStackTrace(e, err)
    return 2
  }
  return cliCommandLine().apply {
    setOut(out)
    setErr(err)
    setExecutionExceptionHandler { exception, command, _ ->
      command.err.println("Error: ${exception.message ?: exception.javaClass.simpleName}")
      if (stacktrace) printStackTrace(exception, command.err)
      2
    }
  }.execute(*expanded)
}

internal fun cliCommandLine(): CommandLine = CommandLine(RootCommand()).withCliParsing().apply {
  val obfuscate = subcommands.getValue("obfuscate")
  renderHelpSections(this, commandSpec.mixins().getValue("obfuscation"))
  renderHelpSections(obfuscate, obfuscate.commandSpec)
}

/** Help headings of the option mixins of [ObfuscateCommand], by property name and in display order. */
private val helpSections = listOf(
  "recipe" to "Recipe & scope",
  "renaming" to "Renaming & packages",
  "literals" to "Strings & numbers",
  "flow" to "Control flow & arithmetic",
  "virtualization" to "Virtualization",
  "stripping" to "Stripping & metadata",
  "integrity" to "Integrity & keys",
  "keepExclude" to "Keep & exclude",
  "io" to "Output & diagnostics",
  "budgets" to "Budgets (advanced)",
)

/** Lists the options of each mixin of [options] under its own heading in the usage help of [command]. */
private fun renderHelpSections(command: CommandLine, options: CommandSpec) {
  val sections = helpSections.map { (mixin, heading) -> heading to options.mixins().getValue(mixin).options() }
  val sectioned = sections.flatMap { (_, members) -> members.map { it.longestName() } }.toSet()
  command.helpSectionMap[UsageMessageSpec.SECTION_KEY_OPTION_LIST] = CommandLine.IHelpSectionRenderer { help ->
    val general = help.commandSpec().options().filter { !it.hidden() && it.longestName() !in sectioned }
    help.optionListExcludingGroups(general) + sections.joinToString("") { (heading, members) ->
      help.createHeading("%n$heading:%n") + help.optionListExcludingGroups(members.filter { !it.hidden() })
    }
  }
}

/** The parser settings of the whole CLI, also for options read from an `assemble --artifact-args` file. */
internal fun CommandLine.withCliParsing(): CommandLine = apply {
  isCaseInsensitiveEnumValuesAllowed = true
  isOverwrittenOptionsAllowed = true
}

internal class Version: CommandLine.IVersionProvider {
  // Read from the running jar's manifest (Implementation-Version, set by the build) rather than a
  // hard-coded literal, so the reported version tracks the actual build. Falls back when the classes
  // are not loaded from a jar with that attribute (e.g. a test or IDE run).
  override fun getVersion(): Array<out String> =
    arrayOf("obfaryn " + (Version::class.java.`package`?.implementationVersion ?: "(dev)"))
}

@Command(
  name = "obfaryn", mixinStandardHelpOptions = true, abbreviateSynopsis = true,
  description = ["Obfuscate a JAR. The default output is INPUT-obfuscated.jar beside the input."],
  footer = ["Options may precede or follow INPUT. Use @args.txt to read arguments from a file.",
    "Use --profile NAME (minimal, balanced or aggressive) to apply a built-in bundle of defaults as " +
      "a baseline; any explicit option after it wins. Same bundles as the Gradle 'profile'; see " +
      "'list-profiles'. Consumed before parsing, like --preset; compose custom bundles with --preset.",
    "Use --preset NAME to expand <dir>/NAME.args from --preset-dir (highest priority, repeatable) or " +
      ".obfaryn/presets then ~/.obfaryn/presets; see 'list-presets'. --preset/--preset-dir are not " +
      "ordinary options: they are consumed before parsing, the same way as @file.",
    "Add --stacktrace to print the full cause chain and stack trace on failure, instead of just " +
      "the one-line error; like --preset, it is consumed before parsing, not an ordinary option."],
  versionProvider = Version::class,
  subcommands = [ObfuscateCommand::class, AssembleCommand::class, DeobfuscateCommand::class, DiagnoseCommand::class, DiagnoseSetCommand::class, AbiDiffCommand::class, ConsistencyCheckCommand::class, ListExtensionsCommand::class, ListProfilesCommand::class, ListPresetsCommand::class, SavePresetCommand::class, CompletionCommand::class],
)
internal class RootCommand : Callable<Int> {
  @Mixin var obfuscation = ObfuscateCommand()
  override fun call(): Int = obfuscation.call()
}

/** Recipe & scope: which pipeline runs, on what, with which platform and roots. */
internal class RecipeOptions {
  @Option(names = ["--protection"], paramLabel = "LEVEL", description = ["Protection level: standard (default) or strong; strong requires application roots and enables control flow and output checks; VM selection stays explicit."])
  var protectionLevel = ProtectionLevel.STANDARD
  @Option(names = ["--platform"], paramLabel = "ID", completionCandidates = PlatformCandidates::class, description = ["Platform ID (default: auto)."])
  var platform = "auto"
  @Option(names = ["--also-platform"], paramLabel = "ID", description = ["Compose an additional explicitly named platform; repeatable."])
  var additionalPlatforms = mutableListOf<String>()
  @Option(names = ["--platform-option"], paramLabel = "KEY=VALUE", converter = [PlatformOptionConverter::class], description = ["Platform option; repeatable."])
  var platformOptions = mutableListOf<PlatformOption>()
  @Option(names = ["--application-package"], paramLabel = "PACKAGE", description = ["Additional application package root; repeatable."])
  var applicationPackages = mutableListOf<String>()
  @Option(names = ["--seed"], paramLabel = "N", description = ["Seed for reproducible obfuscation."])
  var seed: Long? = null
  @Option(names = ["--package"], paramLabel = "ID", description = ["Add an explicitly selected transformation package; repeatable."])
  var packageIds = mutableListOf<String>()
  @Option(names = ["--no-default-package"], description = ["Start with an empty pipeline instead of the standard recipe."])
  var noDefaultPackage = false
  @Option(names = ["--extension"], paramLabel = "JAR", description = ["Host extension JAR containing package or platform providers; repeatable."])
  var extensionJars = mutableListOf<Path>()
  @Option(names = ["--classpath"], paramLabel = "PATH", description = ["Dependency JAR or directory; repeatable."])
  var classpath = mutableListOf<Path>()
  @Option(names = ["--apply-mapping"], paramLabel = "FILE", description = ["Re-apply the renames from a previously obfuscated artifact's mapping so references to it match its shipped names; repeatable. That artifact must also be on --classpath."])
  var appliedMappings = mutableListOf<Path>()
}

/** Renaming & packages: name changes and package relocation. */
internal class RenamingOptions {
  @Option(names = ["--no-rename"], description = ["Disable class, method, and field renaming."])
  var noRename = false
  @Option(names = ["--no-rename-classes"], description = ["Disable class renaming."])
  var noRenameClasses = false
  @Option(names = ["--no-rename-methods"], description = ["Disable method renaming."])
  var noRenameMethods = false
  @Option(names = ["--no-rename-fields"], description = ["Disable field renaming."])
  var noRenameFields = false
  @Option(names = ["--flatten-packages"], description = ["Flatten renamed classes into --target-package."])
  var flattenPackages = false
  @Option(names = ["--target-package"], paramLabel = "PACKAGE", description = ["Destination package; requires --flatten-packages."])
  var targetPackage: String? = null
}

/** Strings & numbers: literal obfuscation knobs. */
internal class LiteralOptions {
  @Option(names = ["--no-string-encryption"], description = ["Disable string literal encryption."])
  var noStringEncryption = false
  @Option(names = ["--diversify-string-codecs"], description = ["Draw one string-encryption codec per class from the bundled set (the configured strategy plus the other built-in codecs) instead of one codec for the whole archive, so a static attack that reimplements one decoder no longer covers every class. Baseline diversity only: it does not remove the per-class decoder oracle. Off (the default) keeps the single-codec path, byte-identical to builds without the option. Requires string encryption."])
  var diversifyStringCodecs = false
  @Option(names = ["--externalize-strings"], description = ["Store encrypted string payloads in one archive resource read at run time, instead of inline constant-pool entries. Requires string encryption."])
  var externalizeStrings = false
  @Option(names = ["--no-string-constant-fields"], description = ["Disable extraction of string constant fields."])
  var noStringConstantFields = false
  @Option(names = ["--no-number-obfuscation"], description = ["Disable numeric literal obfuscation."])
  var noNumberObfuscation = false
  @Option(names = ["--floating-point-constant-fields"], description = ["Hoist each selected float/double literal into a synthesized static final field (read via GETSTATIC), obfuscating its value once in <clinit> instead of inline on each call; keeps a hot method's body literal-free at near-zero steady-state cost. Requires numeric obfuscation."])
  var floatingPointConstantFields = false
  @Option(names = ["--externalize-numbers"], description = ["Store selected numeric constants in that same archive resource, read at run time by offset, instead of arithmetic expressions. Requires numeric obfuscation."])
  var externalizeNumbers = false
  @Option(names = ["--no-number-constant-fields"], description = ["Disable extraction of numeric constant fields."])
  var noNumberConstantFields = false
}

/** Control flow & arithmetic: branch, call and integer-arithmetic transforms. */
internal class FlowOptions {
  @Option(names = ["--control-flow"], description = ["Obfuscate branches and switches."])
  var controlFlow = false
  @Option(names = ["--control-flow-mode"], paramLabel = "MODE", description = ["Mode: inherit (default), none, light or dispatch. Explicit modes override --protection and legacy control-flow switches."])
  var controlFlowMode = ControlFlowMode.INHERIT
  @Option(names = ["--lightweight-control-flow"], description = ["Reorder direct-branch blocks without a state dispatcher; overrides dispatch mode."])
  var lightweightControlFlow = false
  @Option(names = ["--call-indirection"], description = ["Encrypt call linkage using constant invokedynamic sites; requires application roots."])
  var callIndirection = false
  @Option(names = ["--prelink-calls"], description = ["Generate an explicit bounded prelink API; requires --call-indirection."])
  var prelinkCalls = false
  @Option(names = ["--integer-arithmetic"], description = ["Rewrite bounded int/long addition, subtraction and XOR expressions."])
  var integerArithmetic = false
  @Option(names = ["--arithmetic-operations"], description = ["Maximum arithmetic rewrites per method (default: 16)."])
  var arithmeticOperations = 16
}

/** Virtualization: method-to-interpreter selection and reporting. */
internal class VirtualizationOptions {
  @Option(names = ["--virtualize-method"], paramLabel = "REGEX", description = ["Select methods for virtualization; repeatable."])
  var virtualizeMethods = mutableListOf<String>()
  @Option(names = ["--exclude-virtualization"], paramLabel = "REGEX", description = ["Exclude methods from virtualization; repeatable."])
  var excludeVirtualization = mutableListOf<String>()
  @Option(names = ["--virtualization-mode"], paramLabel = "SELECTION", completionCandidates = VirtualizationModeCandidates::class, converter = [VirtualizationModeConverter::class], description = ["Selection mode: strict (default) or eligible."])
  var virtualizationMode = VirtualizationSelectionMode.STRICT
  @Option(names = ["--virtualization-analyze-only"], description = ["Analyze eligibility without writing output or mapping."])
  var virtualizationAnalyzeOnly = false
  @Option(names = ["--virtualization-report"], paramLabel = "FILE", description = ["Write a JSON virtualization eligibility report."])
  var virtualizationReport: Path? = null
  @Option(names = ["--virtualization-runtime-group-size"], paramLabel = "N", description = ["Maximum methods per runtime group (positive; default: 8)."])
  var virtualizationRuntimeGroupSize = 8
  @Option(names = ["--require-virtualized"], paramLabel = "REGEX", description = ["Fail the build unless a selected, eligible method matches this regex (over the original owner.method(descriptor) identity); a guardrail against a core method silently dropping out of virtualization. Repeatable."])
  var requiredVirtualized = mutableListOf<String>()
  @Option(names = ["--virtualize-follow-lambdas"], description = ["Also virtualize the synthetic bodies of lambdas/SAM conversions created inside a selected method (owner analysis over original identities). Opt a single lambda out with an Obfaryn.noVirtualize() call in its body. Requires virtualization."])
  var virtualizeFollowLambdas = false
  @Option(names = ["--virtualize-decoders"], description = ["Virtualize the injected runtime decoder itself so the plain decode routine is not in the shipped bytecode. With the built-in open-source codec this alone does not defeat static recovery (public algorithm, per-site key at the call sites); its value is with a non-public codec and key/tweak hiding. v1 covers the per-class string decryptor; its per-site cache keeps interpreter overhead to the first access of each string site. Requires string encryption."])
  var virtualizeDecoders = false
}

/** Stripping & metadata: what readability evidence is removed or kept. */
internal class StrippingOptions {
  @Option(names = ["--strip-kotlin-metadata"], description = ["Strip Kotlin metadata throughout the JAR."])
  @Suppress("UNUSED")
  fun stripKotlinMetadata(enabled: Boolean) {
    stripMetadata = enabled
  }
  @Option(names = ["--preserve-kotlin-metadata"], description = ["Preserve Kotlin metadata and protect Kotlin class names."])
  @Suppress("UNUSED")
  fun preserveKotlinMetadata(enabled: Boolean) {
    if (enabled) {
      stripMetadata = false
      kotlinMetadataMode = KotlinMetadataMode.PRESERVE
    }
  }
  var stripMetadata = false
  var kotlinMetadataMode = KotlinMetadataMode.AUTO
  @Option(names = ["--keep-debug-info"], description = ["Preserve source names, line numbers, and local variable debug data."])
  var keepDebugInfo = false
  @Option(names = ["--strip-generic-signatures"], description = ["Remove generic signature attributes."])
  var stripGenericSignatures = false
  @Option(names = ["--keep-method-parameters"], description = ["Preserve method parameter-name metadata."])
  var keepMethodParameters = false
  @Option(names = ["--strip-parameter-names"], description = ["Blank the names baked into Kotlin Intrinsics null checks and lateinit access errors; may change exception messages, so keep classes that reflect on them."])
  var stripParameterNames = false
  @Option(names = ["--strip-data-class-tostring"], description = ["Drop the original class/field-name labels from a Kotlin data class's synthetic toString() (field values still render); keep classes whose toString() text is parsed at runtime."])
  var stripDataClassToString = false
  @Option(names = ["--keep-obfuscation-annotations"], description = ["Keep Obfaryn's own build-time policy annotations in the output. They are stripped by default: runtime-invisible, but they reveal in plaintext which methods were protected."])
  var keepObfuscationAnnotations = false
  @Option(names = ["--keep-annotation"], paramLabel = "ANNOTATION", description = ["Annotation type (FQCN or descriptor) to never strip from output; repeatable. Overrides --strip-annotation and the default."])
  var keepAnnotations = mutableListOf<String>()
  @Option(names = ["--strip-annotation"], paramLabel = "ANNOTATION", description = ["Additional annotation type (FQCN or descriptor) to strip from output; repeatable."])
  var stripAnnotations = mutableListOf<String>()
}

/** Integrity & keys: shipped key material and digest coupling. */
internal class IntegrityOptions {
  @Option(names = ["--integrity-private-key"], paramLabel = "FILE", description = ["PKCS#8 RSA private key; requires a public key."])
  var integrityPrivateKey: Path? = null
  @Option(names = ["--integrity-public-key"], paramLabel = "FILE", description = ["X.509 RSA public key; requires a private key."])
  var integrityPublicKey: Path? = null
  @Option(names = ["--integrity-key-binding"], paramLabel = "BINDING", completionCandidates = IntegrityKeyBindingCandidates::class, converter = [IntegrityKeyBindingConverter::class], description = ["Couple the integrity digest to the string-encryption key: off (default), detect (verify only), or key (bind; requires integrity keys)."])
  var integrityKeyBinding: IntegrityKeyBinding = IntegrityKeyBinding.OFF
  @Option(names = ["--chained-keys"], paramLabel = "CHAIN", completionCandidates = ChainedKeysCandidates::class, converter = [ChainedKeysConverter::class], description = ["Chain string-decryption keys to execution order so a decode lifted out of its flow recovers the wrong key: off (default), or linear (straight-line runs)."])
  var chainedKeys: ChainedKeys = ChainedKeys.OFF
  @Option(names = ["--split-key-material"], description = ["Disperse a shipped decryption-key resource across shards (no single key resource) and let a provider codec bind the reassembled key to runtime context. Off by default; the standard pipeline ships no key resource, so it affects provider codecs (e.g. pro:hardened-*)."])
  var splitKeyMaterial = false
}

/** Keep & exclude: what to protect from transformation. */
internal class KeepExcludeOptions {
  @Option(names = ["--keep"], paramLabel = "RULE", description = ["Keep class, package.**, class#method(desc), or class#field; repeatable."])
  var keep = mutableListOf<String>()
  @Option(names = ["--exclude-class"], paramLabel = "REGEX", description = ["Exclude matching classes; repeatable."])
  var excludeClasses = mutableListOf<String>()
  @Option(names = ["--exclude-resource"], paramLabel = "REGEX", description = ["Exclude matching resources; repeatable."])
  var excludeResources = mutableListOf<String>()
  @Option(names = ["--exclude-renaming"], paramLabel = "REGEX", description = ["Prevent renaming matching classes; repeatable."])
  var excludeRenaming = mutableListOf<String>()
  @Option(names = ["--disable-feature"], paramLabel = "FEATURE=REGEX", converter = [FeatureExclusionConverter::class], description = ["Disable a feature for matching original methods; repeatable. Features: strings, numbers, control-flow, calls, integer-arithmetic, constant-fields."])
  var featureExclusions = mutableListOf<ProtectionRule>()
}

/** Output & diagnostics: destinations, reports and verification. */
internal class OutputDiagnosticOptions {
  @Option(names = ["-o", "--output"], paramLabel = "JAR", description = ["Output JAR (default: INPUT-obfuscated.jar)."])
  var output: Path? = null
  @Option(names = ["--mapping"], paramLabel = "FILE", description = ["Write the rename mapping."])
  var mapping: Path? = null
  @Option(names = ["--report"], paramLabel = "FILE", description = ["Write a JSON summary."])
  var report: Path? = null
  @Option(names = ["--transformation-report"], paramLabel = "FILE", description = ["Write per-method decisions, reasons and structural costs as JSON."])
  var transformationReport: Path? = null
  @Option(names = ["--verify-output"], description = ["Validate emitted classes with ASM."])
  var verifyOutput = false
  @Option(names = ["--recompute-frames"], description = ["Recompute StackMap frames."])
  var recomputeFrames = false
  @Option(names = ["--dry-run"], description = ["Transform in memory without writing output or mapping."])
  var dryRun = false
  @Option(names = ["--experimental-reflection-scan"], description = ["Experimental: also warn when a Class.forName/loadClass name is built dynamically but carries an application-package prefix. Heuristic; keeps nothing automatically."])
  var experimentalReflectionScan = false
}

/** Budgets (advanced): caps on per-method growth and body-pass eligibility. */
internal class BudgetOptions {
  @Option(names = ["--max-input-instructions"], paramLabel = "N", description = ["Skip a body pass above this input instruction count (default: unlimited)."])
  var maxInputInstructions: Int? = null
  @Option(names = ["--max-input-branches"], paramLabel = "N", description = ["Skip a body pass above this input branch count (default: unlimited)."])
  var maxInputBranches: Int? = null
  @Option(names = ["--max-added-instructions"], paramLabel = "N", description = ["Maximum cumulative added instructions per method (default: unlimited)."])
  var maxAddedInstructions: Int? = null
  @Option(names = ["--max-growth-percent"], description = ["Maximum cumulative instruction size relative to original; subject to --growth-allowance-instructions (100 = unchanged with allowance 0)."])
  var maxGrowthPercent: Int? = null
  @Option(names = ["--growth-allowance-instructions"], paramLabel = "N", description = ["Minimum cumulative added-instruction allowance for the percentage check (default: 64; 0 = strict ratio). Other limits still apply."])
  var growthAllowanceInstructions = 64
  @Option(names = ["--max-output-code-bytes"], paramLabel = "N", description = ["Maximum estimated method code bytes, 1..65535 (default: 65535)."])
  var maxOutputCodeBytes = 65535
}

@Command(name = "obfuscate", mixinStandardHelpOptions = true, abbreviateSynopsis = true, description = ["Obfuscate a JAR."])
internal open class ObfuscateCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec

  @Parameters(index = "0", arity = "0..1", paramLabel = "INPUT", description = ["Input JAR (required for obfuscation)."])
  lateinit var input: Path

  // Mixins, not argument groups: Picocli starts a group over, resetting all its options, when one of
  // them is repeated, which silently dropped settings. The help sections come from [helpSections].
  @Mixin var recipe = RecipeOptions()
  @Mixin var renaming = RenamingOptions()
  @Mixin var literals = LiteralOptions()
  @Mixin var flow = FlowOptions()
  @Mixin var virtualization = VirtualizationOptions()
  @Mixin var stripping = StrippingOptions()
  @Mixin var integrity = IntegrityOptions()
  @Mixin var keepExclude = KeepExcludeOptions()
  @Mixin var io = OutputDiagnosticOptions()
  @Mixin var budgets = BudgetOptions()

  internal fun configuration(): ObfuscationConfig {
    require(virtualization.virtualizationRuntimeGroupSize > 0) { "--virtualization-runtime-group-size must be positive" }
    return ObfuscationConfig(
      protectionLevel = recipe.protectionLevel,
      stripDebugInfo = !stripping.keepDebugInfo,
      stripKotlinMetadata = stripping.stripMetadata, stringEncryption = !literals.noStringEncryption, numberObfuscation = !literals.noNumberObfuscation,
      stringConstantFields = !literals.noStringConstantFields, numberConstantFields = !literals.noNumberConstantFields,
      externalizeStrings = literals.externalizeStrings, externalizeNumbers = literals.externalizeNumbers,
      floatingPointConstantFields = literals.floatingPointConstantFields,
      kotlinMetadataMode = stripping.kotlinMetadataMode, applicationPackages = recipe.applicationPackages,
      renameClasses = !renaming.noRename && !renaming.noRenameClasses, renameMethods = !renaming.noRename && !renaming.noRenameMethods,
      renameFields = !renaming.noRename && !renaming.noRenameFields,
      seed = recipe.seed, platform = recipe.platform, additionalPlatforms = recipe.additionalPlatforms.toList(), platformOptions = recipe.platformOptions.associate { it.key to it.value }, keep = keepExclude.keep,
      verifyOutput = io.verifyOutput, experimentalReflectionScan = io.experimentalReflectionScan, dryRun = io.dryRun,
      stripGenericSignatures = stripping.stripGenericSignatures, stripMethodParameters = !stripping.keepMethodParameters,
      stripParameterNames = stripping.stripParameterNames,
      stripDataClassToString = stripping.stripDataClassToString,
      keepObfuscationAnnotations = stripping.keepObfuscationAnnotations,
      keepAnnotations = stripping.keepAnnotations, stripAnnotations = stripping.stripAnnotations,
      classpath = recipe.classpath, appliedMappings = recipe.appliedMappings, recomputeFrames = io.recomputeFrames,
      excludeClasses = keepExclude.excludeClasses, excludeResources = keepExclude.excludeResources, excludeRenaming = keepExclude.excludeRenaming,
      targetPackage = renaming.targetPackage, flattenPackages = renaming.flattenPackages, controlFlow = flow.controlFlow,
      lightweightControlFlow = flow.lightweightControlFlow, callIndirection = flow.callIndirection,
      controlFlowMode = flow.controlFlowMode, protectionRules = keepExclude.featureExclusions.toList(),
      integerArithmetic = flow.integerArithmetic, maxArithmeticOperationsPerMethod = flow.arithmeticOperations,
      prelinkCalls = flow.prelinkCalls, transformationReport = io.transformationReport,
      transformationBudget = TransformationBudget(
        budgets.maxInputInstructions, budgets.maxInputBranches, budgets.maxAddedInstructions, budgets.maxGrowthPercent, budgets.maxOutputCodeBytes, budgets.growthAllowanceInstructions),
      virtualizeMethods = virtualization.virtualizeMethods,
      excludeVirtualization = virtualization.excludeVirtualization,
      integrityPrivateKey = integrity.integrityPrivateKey, integrityPublicKey = integrity.integrityPublicKey,
      integrityKeyBinding = integrity.integrityKeyBinding,
      chainedKeys = integrity.chainedKeys,
      splitKeyMaterial = integrity.splitKeyMaterial,
      virtualizationRuntimeGroupSize = virtualization.virtualizationRuntimeGroupSize,
      virtualizationSelectionMode = virtualization.virtualizationMode, virtualizationReport = virtualization.virtualizationReport,
      virtualizationAnalyzeOnly = virtualization.virtualizationAnalyzeOnly,
      requiredVirtualized = virtualization.requiredVirtualized,
      virtualizeFollowLambdas = virtualization.virtualizeFollowLambdas,
      virtualizeDecoders = virtualization.virtualizeDecoders,
      diversifyStringCodecs = literals.diversifyStringCodecs,
    )
  }

  override fun call(): Int {
    if (!::input.isInitialized) throw CommandLine.ParameterException(spec.commandLine(), "Missing required parameter: 'INPUT'. Use --help for usage.")
    val out = io.output ?: input.resolveSibling(input.fileName.toString().removeSuffix(".jar") + "-obfuscated.jar")
    val config = configuration()
    io.report?.let { summary ->
      val sensitive = listOfNotNull(input, out, io.mapping ?: out.resolveSibling(out.fileName.toString().removeSuffix(".jar") + ".mapping.txt"),
        config.transformationReport, config.virtualizationReport ?: if (config.protectionLevel == ProtectionLevel.STRONG)
          out.resolveSibling(out.fileName.toString().removeSuffix(".jar") + ".virtualization.json") else null,
        config.integrityPrivateKey, config.integrityPublicKey) + config.classpath + config.appliedMappings + recipe.extensionJars
      if (Files.isDirectory(summary) || sensitive.any { ArtifactPaths.sameFile(it, summary) }) {
        throw CommandLine.ParameterException(spec.commandLine(), "--report must use a different file from input, output, dependencies, keys and other reports")
      }
    }
    recipe.extensionJars.forEach { require(Files.isRegularFile(it)) { "Extension JAR does not exist: $it" } }
    val result = withExtensionClassLoader(
      recipe.extensionJars.map { it.toUri().toURL() }, Thread.currentThread().contextClassLoader) {
      val packages = (if (recipe.noDefaultPackage) emptyList() else listOf(StandardPackage(config))) +
        TransformationPackages.select(recipe.packageIds,
          MapPlatformOptions(config.platformOptions)
        )
      Obfuscator(config, packages = packages, protectedInputs = recipe.extensionJars).obfuscate(input, out, io.mapping)
    }
    val writer = spec.commandLine().out
    writer.println("Loaded ${result.classesLoaded} classes, ${result.resourcesLoaded} resources")
    writer.println("Platform: ${result.platform}")
    writer.println("Strings encrypted: ${result.stringsEncrypted}")
    writer.println("Constants obfuscated: ${result.constantsObfuscated}")
    writer.println("Classes renamed: ${result.classesRenamed}")
    writer.println("Methods renamed: ${result.methodsRenamed}")
    writer.println("Fields renamed: ${result.fieldsRenamed}")
    writer.println("Branches obfuscated: ${result.branchesObfuscated}")
    writer.println("Methods virtualized: ${result.methodsVirtualized}")
    result.transformerReports.forEach { pass ->
      writer.println("Transformer ${pass.id}: ${pass.metrics.entries.joinToString { "${it.key}=${it.value}" }}")
    }
    if (virtualization.virtualizationAnalyzeOnly) writer.println("Analyze only: no output or mapping written")
    else if (io.dryRun) writer.println("Dry run: no output or mapping written") else writer.println("Output: ${result.output}")
    result.mappingPreview?.takeIf { it.isNotBlank() }?.let { writer.println("Planned renames:\n$it") }
    result.mapping?.let { writer.println("Mapping: $it") }
    result.warnings.forEach { spec.commandLine().err.println("WARNING: $it") }
    io.report?.let { path ->
      path.parent?.let(Files::createDirectories)
      fun quote(s: String) = "\"" + jsonEscape(s) + "\""
      val json = """{
  "classesLoaded": ${result.classesLoaded},
  "resourcesLoaded": ${result.resourcesLoaded},
  "platform": ${quote(result.platform)},
  "stringsEncrypted": ${result.stringsEncrypted},
  "constantsObfuscated": ${result.constantsObfuscated},
  "classesRenamed": ${result.classesRenamed},
  "methodsRenamed": ${result.methodsRenamed},
  "fieldsRenamed": ${result.fieldsRenamed},
  "branchesObfuscated": ${result.branchesObfuscated},
  "methodsVirtualized": ${result.methodsVirtualized},
  "virtualizationAnalysis": ${result.virtualizationAnalysis?.toJson() ?: "null"},
  "transformerReports": ${result.transformerReports.joinToString(", ", "[", "]") { pass ->
    "{\"id\": ${quote(pass.id)}, \"metrics\": ${pass.metrics.entries.joinToString(", ", "{", "}") { (key, value) -> "${quote(key)}: $value" }}}"
  }},
  "dryRun": ${io.dryRun},
  "warnings": ${result.warnings.joinToString(", ", "[", "]") { quote(it) }}
}
"""
      path.writeText(json)
    }
    writer.flush()
    return 0
  }
}

internal data class PlatformOption(val key: String, val value: String)
internal class FeatureExclusionConverter : CommandLine.ITypeConverter<ProtectionRule> {
  override fun convert(value: String): ProtectionRule {
    val feature = value.substringBefore('=')
    val pattern = value.substringAfter('=', "")
    if (pattern.isBlank()) throw CommandLine.TypeConversionException("--disable-feature requires FEATURE=REGEX with a non-empty regex")
    val key = feature.replace('-', '_').uppercase(Locale.ROOT)
    val selected = BodyFeature.values().firstOrNull { it.name == key }
      ?: (if (':' in feature) runCatching { BodyFeature(feature) }.getOrNull() else null)
      ?: throw CommandLine.TypeConversionException("Unknown feature '$feature'; use strings, numbers, control-flow, calls, integer-arithmetic or constant-fields")
    return try {
      ProtectionRule(pattern, mapOf(selected to false))
    } catch (error: IllegalArgumentException) {
      throw CommandLine.TypeConversionException("Invalid method regex: ${error.message}")
    }
  }
}

internal class PlatformOptionConverter : CommandLine.ITypeConverter<PlatformOption> {
  override fun convert(value: String): PlatformOption {
    if ('=' !in value || value.substringBefore('=').isBlank()) {
      throw CommandLine.TypeConversionException("Platform option must be key=value")
    }
    return PlatformOption(value.substringBefore('='), value.substringAfter('='))
  }
}

internal class PlatformCandidates : ArrayList<String>(listOf("auto") + Platforms.all().map { it.id })
internal class VirtualizationModeCandidates : ArrayList<String>(listOf("strict", "eligible"))
// Lowercase so tab-completion offers `bash`/`zsh` (what users type and the help text shows), not the
// enum's uppercase constant names. Shell parsing accepts either case, but `compgen -W` is case-sensitive.
internal class ShellCandidates : ArrayList<String>(Shell.entries.map { it.name.lowercase() })
internal class VirtualizationModeConverter : CommandLine.ITypeConverter<VirtualizationSelectionMode> {
  override fun convert(value: String): VirtualizationSelectionMode = when (value.lowercase()) {
    "strict" -> VirtualizationSelectionMode.STRICT
    "eligible" -> VirtualizationSelectionMode.ELIGIBLE
    else -> throw CommandLine.TypeConversionException("Virtualization mode must be strict or eligible")
  }
}

internal class IntegrityKeyBindingCandidates : ArrayList<String>(listOf("off", "detect", "key"))
internal class IntegrityKeyBindingConverter : CommandLine.ITypeConverter<IntegrityKeyBinding> {
  override fun convert(value: String): IntegrityKeyBinding = when (value.lowercase()) {
    "off" -> IntegrityKeyBinding.OFF
    "detect" -> IntegrityKeyBinding.DETECT
    "key" -> IntegrityKeyBinding.KEY
    else -> throw CommandLine.TypeConversionException("Integrity key binding must be off, detect or key")
  }
}

internal class ChainedKeysCandidates : ArrayList<String>(listOf("off", "linear"))
internal class ChainedKeysConverter : CommandLine.ITypeConverter<ChainedKeys> {
  override fun convert(value: String): ChainedKeys = when (value.lowercase()) {
    "off" -> ChainedKeys.OFF
    "linear" -> ChainedKeys.LINEAR
    "dominator" -> throw CommandLine.TypeConversionException("chained-keys=dominator is not yet implemented; use linear")
    else -> throw CommandLine.TypeConversionException("Chained keys must be off or linear")
  }
}

@Command(name = "deobfuscate-stacktrace", mixinStandardHelpOptions = true, description = ["Restore class, exception and method names in a stacktrace using a mapping file."])
internal class DeobfuscateCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec
  @Option(names = ["--mapping"], required = true, paramLabel = "FILE", description = ["Rename mapping file."])
  lateinit var mapping: Path
  @Parameters(index = "0", arity = "0..1", paramLabel = "STACKTRACE",
    description = ["Stacktrace text file; read from standard input when omitted or '-'."])
  var stacktrace: Path? = null

  override fun call(): Int {
    val text = stacktrace?.takeIf { it.toString() != "-" }?.readText()
      ?: System.`in`.readBytes().toString(Charsets.UTF_8)
    spec.commandLine().out.print(Mapping.read(mapping).deobfuscateStacktrace(text))
    spec.commandLine().out.flush()
    return 0
  }
}

@Command(
  name = "list-extensions", mixinStandardHelpOptions = true,
  description = ["List platform and transformation-package providers visible to the host, without transforming a JAR."],
)
internal class ListExtensionsCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec
  @Option(names = ["--extension"], paramLabel = "JAR", description = ["Host extension JAR to scan in addition to the CLI's own classpath; repeatable."])
  var extensionJars = mutableListOf<Path>()

  override fun call(): Int {
    extensionJars.forEach { require(Files.isRegularFile(it)) { "Extension JAR does not exist: $it" } }
    val writer = spec.commandLine().out
    withExtensionClassLoader(
      extensionJars.map { it.toUri().toURL() }, Thread.currentThread().contextClassLoader) {
      ExtensionListing.lines().forEach(writer::println)
    }
    writer.flush()
    return 0
  }
}

@Command(
  name = "list-profiles", mixinStandardHelpOptions = true,
  description = ["List the built-in profiles (--profile NAME) and the settings each applies as a baseline."],
)
internal class ListProfilesCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec

  override fun call(): Int {
    val writer = spec.commandLine().out
    writer.println("Profiles (--profile NAME); explicit options after --profile override these:")
    Profiles.builtIn.forEach { (name, settings) ->
      writer.println("  $name")
      writer.println("    ${Profiles.describe(settings)}")
    }
    writer.println("Compose a custom bundle with --preset; see 'list-presets'.")
    writer.flush()
    return 0
  }
}

@Command(
  name = "list-presets", mixinStandardHelpOptions = true,
  description = ["List named presets (<dir>/NAME.args files) visible in the preset directories, without applying one."],
)
internal class ListPresetsCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec
  @Option(names = ["--preset-dir"], paramLabel = "DIR", description = ["Additional preset directory to scan, highest priority first; repeatable."])
  var presetDirs = mutableListOf<Path>()
  @Option(names = ["--show", "-v"], description = ["Also print each preset's argument lines, so you can read a recipe without opening the file."])
  var show = false

  override fun call(): Int {
    val writer = spec.commandLine().out
    val dirs = presetDirs + defaultPresetDirs()
    writer.println("Presets (--preset NAME):")
    val seen = linkedSetOf<String>()
    for (dir in dirs) {
      if (!Files.isDirectory(dir)) continue
      Files.list(dir).use { entries ->
        entries.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".args") }
          .sorted().forEach { file ->
            val name = file.fileName.toString().removeSuffix(".args")
            if (seen.add(name)) {
              writer.println("  $name  ($file)")
              if (show) {
                runCatching { Files.readAllLines(file) }.getOrDefault(emptyList())
                  .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                  .forEach { writer.println("      $it") }
              }
            }
          }
      }
    }
    if (seen.isEmpty()) writer.println("  (none found; create <dir>/NAME.args under ${dirs.joinToString(" or ")})")
    writer.flush()
    return 0
  }
}

@Command(
  name = "save-preset", mixinStandardHelpOptions = true,
  description = ["Write a built-in profile's options to a reusable <dir>/NAME.args preset you can edit and apply with --preset."],
)
internal class SavePresetCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec
  @Parameters(index = "0", paramLabel = "NAME", description = ["Preset name (letters, digits, '-', '_' or '.', no path separators)."])
  lateinit var name: String
  @Option(names = ["--from-profile"], required = true, paramLabel = "PROFILE", description = ["Built-in profile to materialize: minimal, balanced or aggressive."])
  lateinit var fromProfile: String
  @Option(names = ["--preset-dir"], paramLabel = "DIR", description = ["Directory to write the preset into (default: .obfaryn/presets)."])
  var presetDir: Path? = null
  @Option(names = ["--force"], description = ["Overwrite an existing preset of the same name."])
  var force = false

  override fun call(): Int {
    require(presetNamePattern.matches(name)) { "Invalid preset name: $name (use letters, digits, '-', '_' or '.', no path separators)" }
    val settings = Profiles.builtIn[fromProfile.trim().lowercase(Locale.ROOT)]
      ?: throw IllegalArgumentException("Unknown profile: $fromProfile (built-in: ${Profiles.builtIn.keys.joinToString(", ")})")
    val dir = presetDir ?: Paths.get(".obfaryn", "presets")
    val file = dir.resolve("$name.args")
    require(force || !Files.exists(file)) { "Preset already exists: $file (use --force to overwrite)" }
    Files.createDirectories(dir)
    val lines = listOf("# Preset '$name' generated from the '$fromProfile' profile; edit freely.") +
      settings.toProfileArgs()
    Files.write(file, lines)
    val writer = spec.commandLine().out
    writer.println("Wrote preset '$name' to $file")
    writer.println("Apply it with: obfaryn input.jar --preset $name")
    writer.flush()
    return 0
  }
}

@Suppress("UNUSED")
internal enum class Shell { BASH, ZSH }

@Command(name = "completion", mixinStandardHelpOptions = true, description = ["Print a completion script. Source it in bash or zsh (via bashcompinit)."])
internal class CompletionCommand : Callable<Int> {
  @Spec lateinit var spec: CommandSpec
  @Parameters(index = "0", paramLabel = "SHELL", completionCandidates = ShellCandidates::class, description = ["Shell: \${COMPLETION-CANDIDATES}."])
  lateinit var shell: Shell

  override fun call(): Int {
    val writer = spec.commandLine().out
    if (shell == Shell.ZSH) writer.println("autoload -Uz compinit bashcompinit\ncompinit\nbashcompinit")
    writer.print(AutoComplete.bash("obfaryn", spec.root().commandLine()))
    writer.flush()
    return 0
  }
}
