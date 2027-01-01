@file:Suppress("unused")

package com.peco2282.obfaryn.gradle

import com.peco2282.obfaryn.api.MapPlatformOptions
import com.peco2282.obfaryn.api.assembly.TransformationPackage
import com.peco2282.obfaryn.api.protection.ProtectionRule
import com.peco2282.obfaryn.core.Obfuscator
import com.peco2282.obfaryn.api.transformer.StringEncryptionCodec
import com.peco2282.obfaryn.api.transformer.NumberObfuscationStrategy
import com.peco2282.obfaryn.api.transformer.NumberObfuscationSelector
import com.peco2282.obfaryn.api.transformer.PipelineConfigurer
import com.peco2282.obfaryn.api.transformer.TransformerRegistry
import com.peco2282.obfaryn.core.ExtensionListing
import com.peco2282.obfaryn.core.Profiles
import com.peco2282.obfaryn.core.TransformationPackages
import com.peco2282.obfaryn.core.withExtensionClassLoader
import com.peco2282.obfaryn.standard.StandardPackage
import com.peco2282.obfaryn.transformer.RollingStringEncryptionCodec
import com.peco2282.obfaryn.transformer.DefaultNumberObfuscationStrategy
import com.peco2282.obfaryn.transformer.DefaultNumberObfuscationSelector
import org.gradle.api.Action
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.attributes.Usage
import org.gradle.api.model.ObjectFactory
import org.gradle.api.tasks.ClasspathNormalizer
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.process.CommandLineArgumentProvider
import javax.inject.Inject
import java.util.Random


/**
 * An annotation used to mark experimental APIs that require explicit opt-in to utilize.
 *
 * Applying this annotation indicates that the associated API is not yet stable and may be subject
 * to changes or removal in future updates. Users must declare their opt-in explicitly by
 * annotating their code with the specified opt-in annotation.
 *
 * This annotation enforces a strict level of requirement, meaning that using the annotated APIs
 * without opting in will result in a compilation error.
 *
 * @see com.peco2282.obfaryn.annotations.Virtualize
 */
@RequiresOptIn(
  level = RequiresOptIn.Level.ERROR,
  message = "Pattern-based virtualization is experimental. Prefer @Virtualize on the target class or method."
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS, AnnotationTarget.PROPERTY)
annotation class VirtualizeOptIn

/**
 * Configuration options for controlling renaming behavior during obfuscation.
 *
 * This class provides flags to enable or disable renaming for specific types of program elements,
 * such as classes, methods, and fields.
 *
 * @property classes Determines whether classes should be renamed during the obfuscation process.
 * @property methods Determines whether methods should be renamed during the obfuscation process.
 * @property fields Determines whether fields should be renamed during the obfuscation process.
 */
open class RenameOptions {
  var classes = true
  var methods = true
  var fields = true
}

/** String options; [enabled] shares its value with the legacy extension property. */
open class StringOptions internal constructor(private val extension: ObfarynExtension) {
  var enabled: Boolean
    get() = extension.stringEncryption
    set(value) { extension.stringEncryption = value }
  var includeConstantFields = true
  /**
   * Store encrypted payloads in one archive resource read at run time instead of inline
   * constant-pool entries. Applies only when string encryption is enabled; off by default.
   */
  var externalize = false
  var strategy: StringEncryptionCodec = RollingStringEncryptionCodec()
  /**
   * Draw one codec per class from the built-in set (this [strategy] plus the other bundled codecs)
   * instead of using one codec for the whole archive, so a single reimplemented decoder no longer
   * covers every class. Baseline diversity only; off by default.
   */
  var diversifyCodecs = false
  /** Null uses the shared generator controlled by `obfaryn.seed`. */
  var random: Random? = null
}

/** Number options; null [random] uses the shared generator controlled by `obfaryn.seed`. */
open class NumberOptions internal constructor(private val extension: ObfarynExtension) {
  var enabled: Boolean
    get() = extension.numberObfuscation
    set(value) { extension.numberObfuscation = value }
  var includeConstantFields = true
  /**
   * Store selected numeric constants in one archive resource read at run time instead of arithmetic
   * expressions. Applies only when number obfuscation is enabled; off by default.
   */
  var externalize = false
  /**
   * Hoist each selected `float`/`double` literal into a synthesized `static final` field read with a
   * single `GETSTATIC`, obfuscating its value once in `<clinit>` instead of inline on every call.
   * Keeps a hot, non-virtualizable method's body literal-free at near-zero steady-state cost. Applies
   * only when number obfuscation is enabled and where [externalize] does not already store the value;
   * off by default.
   */
  var floatingPointFields = false
  var strategy: NumberObfuscationStrategy = DefaultNumberObfuscationStrategy()
  var selector: NumberObfuscationSelector = DefaultNumberObfuscationSelector()
  var random: Random? = null
}

/** Metadata options are aliases of the extension's existing flat properties. */
open class MetadataOptions internal constructor(private val extension: ObfarynExtension) {
  var stripDebugInfo: Boolean
    get() = extension.stripDebugInfo
    set(value) { extension.stripDebugInfo = value }
  var stripKotlinMetadata: Boolean
    get() = extension.stripKotlinMetadata
    set(value) { extension.stripKotlinMetadata = value }
  var kotlinMetadataMode: String
    get() = extension.kotlinMetadataMode
    set(value) { extension.kotlinMetadataMode = value }
  var stripGenericSignatures: Boolean
    get() = extension.stripGenericSignatures
    set(value) { extension.stripGenericSignatures = value }
  var stripMethodParameters: Boolean
    get() = extension.stripMethodParameters
    set(value) { extension.stripMethodParameters = value }
  var stripParameterNames: Boolean
    get() = extension.stripParameterNames
    set(value) { extension.stripParameterNames = value }
  var stripDataClassToString: Boolean
    get() = extension.stripDataClassToString
    set(value) { extension.stripDataClassToString = value }
  var keepObfuscationAnnotations: Boolean
    get() = extension.keepObfuscationAnnotations
    set(value) { extension.keepObfuscationAnnotations = value }
  var keepAnnotations: List<String>
    get() = extension.keepAnnotations
    set(value) { extension.keepAnnotations = value }
  var stripAnnotations: List<String>
    get() = extension.stripAnnotations
    set(value) { extension.stripAnnotations = value }
}

/** Exclusion lists; aliases of the extension's flat `exclude*` properties, grouped for discovery. */
open class ExcludeOptions internal constructor(private val extension: ObfarynExtension) {
  /** Full-match class regexes hidden from ordinary passes; references inside them are still renamed. */
  var classes: List<String>
    get() = extension.excludeClasses
    set(value) { extension.excludeClasses = value }
  /** Full-match resource-path regexes suppressing resource transformations. */
  var resources: List<String>
    get() = extension.excludeResources
    set(value) { extension.excludeResources = value }
  /** Full-match class regexes suppressing name changes only. */
  var renaming: List<String>
    get() = extension.excludeRenaming
    set(value) { extension.excludeRenaming = value }
}

/** Output-annotation policy; aliases of the extension's flat annotation properties. */
open class AnnotationOptions internal constructor(private val extension: ObfarynExtension) {
  /** Keep Obfaryn's own build-time policy annotations in the output (stripped by default). */
  var keepObfaryn: Boolean
    get() = extension.keepObfuscationAnnotations
    set(value) { extension.keepObfuscationAnnotations = value }
  /** Annotation types (FQCN or descriptor) never stripped; overrides every strip source. */
  var keep: List<String>
    get() = extension.keepAnnotations
    set(value) { extension.keepAnnotations = value }
  /** Additional annotation types (FQCN or descriptor) stripped from the output. */
  var strip: List<String>
    get() = extension.stripAnnotations
    set(value) { extension.stripAnnotations = value }
}

/**
 * Integrity and key-material options; aliases of the extension's flat properties. Groups the knobs
 * that harden the shipped keys and couple them to a build digest. Paths resolve against the project.
 */
open class IntegrityOptions internal constructor(private val extension: ObfarynExtension) {
  /** PKCS#8 RSA private key path; requires [publicKey]. */
  var privateKey: String?
    get() = extension.integrityPrivateKey
    set(value) { extension.integrityPrivateKey = value }
  /** X.509 RSA public key path embedded in the result; requires [privateKey]. */
  var publicKey: String?
    get() = extension.integrityPublicKey
    set(value) { extension.integrityPublicKey = value }
  /** Couples the integrity digest to the string-encryption key: `off`, `detect` or `key`. */
  var keyBinding: String
    get() = extension.integrityKeyBinding
    set(value) { extension.integrityKeyBinding = value }
  /** Chains string-decryption keys to execution order: `off` (byte-identical) or `linear`. */
  var chainedKeys: String
    get() = extension.chainedKeys
    set(value) { extension.chainedKeys = value }
  /** Disperse a shipped key resource across shards for a provider codec to reassemble. */
  var splitKeyMaterial: Boolean
    get() = extension.splitKeyMaterial
    set(value) { extension.splitKeyMaterial = value }
}

/** Apply-mapping options; an alias of the extension's flat [ObfarynExtension.appliedMappings] list. */
open class ApplyMappingOptions internal constructor(private val extension: ObfarynExtension) {
  /** Mapping files whose renames are re-applied; paths resolve against the project directory. */
  var files: List<String>
    get() = extension.appliedMappings
    set(value) { extension.appliedMappings = value }
  /** Appends one mapping file to [files], so several `from(...)` lines accumulate. */
  fun from(path: String) { extension.appliedMappings = extension.appliedMappings + path }
}

/** Output paths resolve relative to the project, not the shell's working directory. */
open class OutputOptions internal constructor(private val extension: ObfarynExtension) {
  /** Null uses `build/libs`, including a customized Gradle build directory. */
  var directory: String? = null
  /** Optional JAR name within [directory]; defaults to the input name plus outputSuffix. */
  var fileName: String? = null
  /** Explicit JAR path, taking precedence over [directory] and [fileName]. */
  var file: String? = null
  /** Explicit mapping path; null puts the mapping beside the output JAR. */
  var mapping: String? = null
  /** In-process JVM bytecode verification of the result; alias of the flat `verifyOutput`. */
  var verify: Boolean
    get() = extension.verifyOutput
    set(value) { extension.verifyOutput = value }
  /** Deterministic, timestamp-free output (byte-identical across builds); alias of the flat `reproducible`. */
  var reproducible: Boolean
    get() = extension.reproducible
    set(value) { extension.reproducible = value }
}

/**
 * Settings for the `smokeTestObfuscatedJar` task, which runs the obfuscated JAR in a forked JVM so
 * the real class loader verifies every class it loads and the configured entry point actually runs.
 *
 * This is an execution check, complementing (not replacing) in-process bytecode verification
 * (`verifyOutput`): the JVM verifies application classes as it loads them by default, so no extra
 * flag is needed, and running [mainClass] exercises the reachable path end to end. It is opt-in:
 * the task is skipped unless [mainClass] is set. The original project JAR is kept off the forked
 * classpath on purpose, so the run cannot silently fall back to the un-obfuscated classes; the
 * obfuscated JAR plus the project's resolved `runtimeClasspath` (external dependencies) are used.
 */
open class SmokeTestOptions {
  /** Fully-qualified main class to run against the obfuscated JAR. Null (default) skips the task. */
  var mainClass: String? = null
  /** Program arguments passed to [mainClass]. */
  var args = listOf<String>()
  /** Extra JVM arguments for the forked run (e.g. `-Xverify:all` to force verification of every class). */
  var jvmArgs = listOf<String>()
  /** Extra runtime classpath entries resolved against the project directory (e.g. a test harness JAR). */
  var additionalClasspath = listOf<String>()
}

/**
 * Advanced pattern-based virtualization settings; prefer source-level `@Virtualize`.
 *
 * [methods] and [excludeMethods] are full-match regexes over original
 * `owner.method(descriptor)` identities. Exclusions win over selections.
 * [mode] is `strict` or `eligible`; analysis-only mode writes a report but no JAR.
 * [requireMethods] are regexes each of which must match some selected, eligible method or the build
 * fails — a guardrail against a core method silently dropping out of virtualization.
 * [followLambdas] also virtualizes the synthetic bodies of lambdas/SAM conversions created inside a
 * selected method; opt a single lambda out with an `Obfaryn.noVirtualize()` call in its body.
 * [decoders] virtualizes the injected runtime decoder itself (v1: the per-class string decryptor), so
 * the plain decode routine is not in the shipped bytecode; with the built-in open-source codec this
 * alone does not defeat static recovery (public algorithm, per-site key at the call sites), so its
 * value is with a non-public codec and key/tweak hiding. Requires string encryption.
 */
open class VirtualizationOptions {
  var methods = listOf<String>()
  var excludeMethods = listOf<String>()
  var requireMethods = listOf<String>()
  var followLambdas = false
  var decoders = false
  var runtimeGroupSize = 8
  var mode = "strict"
  var analyzeOnly = false
  var report: String? = null
}

/**
 * Configuration class for the Obfaryn plugin, providing options for code obfuscation.
 *
 * This class allows users to customize various aspects of the obfuscation process, such as
 * renaming of program elements, stripping debug information, applying control flow transformations,
 * and virtualizing methods. The configuration options are exposed as properties that can
 * be modified in the build script.
 *
 * @property profile Optional named bundle of recommended defaults (`minimal`, `balanced`,
 * `aggressive`, or one registered with [registerProfile]), applied as a baseline the moment it is
 * assigned; set it first and override specifics afterwards. Null or "none" selects no profile.
 * @property platform Defines the target platform for the obfuscation process. Defaults to "auto".
 * @property outputSuffix Specifies the suffix to be appended to the output file name. Defaults to "obfuscated".
 * @property stringEncryption Determines whether string literals should be encrypted during obfuscation.
 * @property numberObfuscation Determines whether numeric constants should be obfuscated.
 * @property stripDebugInfo Indicates whether debug information, such as line numbers and local variable tables,
 * should be removed from the bytecode.
 * @property stripKotlinMetadata Indicates whether Kotlin-specific metadata annotations should be removed.
 * @property kotlinMetadataMode Specifies the mode for handling Kotlin metadata. Defaults to "auto".
 * @property applicationPackages A list of application package prefixes used to identify classes to obfuscate.
 * @property stripGenericSignatures Indicates whether generic type signatures should be stripped from bytecode.
 * @property stripMethodParameters Indicates whether method parameter names should be removed.
 * @property stripParameterNames Blanks the names baked into Kotlin `Intrinsics` null checks and lateinit
 * access errors; opt-in because it alters those exception messages. Default on under the `aggressive` profile.
 * @property stripDataClassToString Strips the original class/field-name labels from a Kotlin data class's
 * synthetic `toString()` (field values still render); opt-in. Default on under the `aggressive` profile.
 * @property keepObfuscationAnnotations Keeps Obfaryn's own build-time policy annotations
 * (`com.peco2282.obfaryn.annotations.*`) in the output. They are stripped by default: runtime-invisible,
 * but they reveal in plaintext which methods were protected. Overridden per annotation by [keepAnnotations].
 * @property keepAnnotations Annotation types (fully-qualified names or descriptors) never stripped from
 * the output, overriding every strip source including the default.
 * @property stripAnnotations Additional annotation types (fully-qualified names or descriptors) stripped
 * from the output. An entry listed in both [keepAnnotations] and this is rejected.
 * @property verifyOutput Enables verification of the output bytecode to ensure correctness.
 * @property reproducible Ensures that the obfuscation process produces consistent outputs for identical inputs.
 * @property recomputeFrames Recomputes stack frames for the obfuscated bytecode if enabled.
 * @property classpath A list of additional paths to include in the classpath for the obfuscation process.
 * @property appliedMappings Mapping files from previously obfuscated artifacts (typically a separately
 *   shipped API) whose renames are re-applied, so references to them match their shipped names. Those
 *   artifacts must also be on [classpath]. Paths are resolved against the project directory.
 * @property seed An optional seed value for initializing the random number generator used in obfuscation.
 * @property keep A list of patterns specifying elements to be excluded from obfuscation.
 * @property excludeClasses A list of class names to exclude from the obfuscation process.
 * @property excludeResources A list of resource files to exclude from the obfuscation process.
 * @property excludeRenaming A list of patterns specifying elements to be excluded from renaming.
 * @property targetPackage Specifies the target package for relocating renamed classes.
 * @property controlFlow Enables keyed switch dispatch with direct-branch fallback.
 * @property lightweightControlFlow Restricts control flow to direct-branch block layout changes.
 * @property callIndirection Encodes call linkage using constant invokedynamic sites after renaming.
 * @property flattenPackages Move eligible renamed classes into [targetPackage].
 * @property virtualizationRuntimeGroupSize The group size for runtime virtualization of methods.
 * @property integrityPrivateKey The path to the private key file used for generating integrity checks.
 * @property integrityPublicKey The path to the public key file used for verifying integrity checks.
 * @property integrityKeyBinding Couples the integrity digest to the string-encryption key: `off`
 *   (default), `detect` (verify only), or `key` (bind; requires integrity keys).
 * @property chainedKeys Chains string-decryption keys to execution order so a decode lifted out of
 *   its flow recovers the wrong key: `off` (default, byte-identical) or `linear` (straight-line runs).
 * @property splitKeyMaterial Disperse a shipped decryption-key resource across shards and let a
 *   provider codec bind the reassembled key to runtime context; `false` by default (byte-identical).
 *   The standard pipeline ships no key resource, so it affects provider codecs (e.g. `pro:hardened-*`).
 * @property rename Encapsulates options for renaming classes, methods, and fields.
 *
 * @constructor Creates a Gradle extension with default configuration values.
 * @see RenameOptions
 */
open class ObfarynExtension @Inject constructor(objects: ObjectFactory) {
  internal val pipelineConfigurers = mutableListOf<PipelineConfigurer>()

  /** Configures a fresh registry per execution; create stateful passes inside this block. */
  fun pipeline(action: Action<TransformerRegistry>) {
    pipelineConfigurers += PipelineConfigurer { action.execute(this) }
  }

  /** Named providers are loaded from obfarynPlatform; no installed provider runs implicitly. */
  var packageIds = listOf<String>()
  var useDefaultPackage = true
  internal val customPackages = mutableListOf<TransformationPackage>()
  /** Supply an API-only recipe directly from a build or convention plugin. */
  fun transformationPackage(value: TransformationPackage) { customPackages += value }

  var platform = "auto"
  var additionalPlatforms = listOf<String>()
  var platformOptions = mapOf<String, String>()
  var outputSuffix = "obfuscated"

  internal val customProfiles = linkedMapOf<String, Action<ObfarynExtension>>()

  /**
   * Registers a named bundle of recommended defaults selectable with [profile]. Register a profile
   * before the `profile = "..."` assignment that uses it (for example from a convention or platform
   * plugin applied first). A built-in profile name cannot be redefined.
   */
  fun registerProfile(name: String, action: Action<ObfarynExtension>) {
    val key = name.trim().lowercase()
    require(key.isNotEmpty()) { "Profile name must not be blank" }
    require(key !in ObfarynProfiles.builtIn) { "Cannot redefine the built-in profile '$name'" }
    customProfiles[key] = action
  }

  /**
   * Applies a named bundle of recommended defaults (`minimal`, `balanced`, `aggressive`, or one
   * added with [registerProfile]) as a baseline. A profile is applied the instant it is assigned
   * and sets ordinary options, so set `profile` first and override specifics afterwards. `null` or
   * `"none"` selects no profile.
   */
  var profile: String? = null
    set(value) {
      field = value
      val key = value?.trim()?.lowercase()
      if (key == null || key.isEmpty() || key == "none") return
      val apply = ObfarynProfiles.builtIn[key] ?: customProfiles[key]?.let { action -> { e: ObfarynExtension -> action.execute(e) } }
      requireNotNull(apply) {
        "Unknown obfaryn profile '$value'. Available: " +
          (ObfarynProfiles.builtIn.keys + customProfiles.keys).sorted().joinToString(", ")
      }
      apply(this)
    }

  var stringEncryption = true
  var numberObfuscation = true
  var stripDebugInfo = true
  var stripKotlinMetadata = false
  var kotlinMetadataMode = "auto"
  var applicationPackages = listOf<String>()
  var stripGenericSignatures = false
  var stripMethodParameters = true
  var stripParameterNames = false
  var stripDataClassToString = false
  var keepObfuscationAnnotations = false
  var keepAnnotations = listOf<String>()
  var stripAnnotations = listOf<String>()
  var verifyOutput = false
  var reproducible = true
  var recomputeFrames = false
  var classpath = listOf<String>()
  var appliedMappings = listOf<String>()
  var seed: Long? = null
  var keep = listOf<String>()
  var excludeClasses = listOf<String>()
  var excludeResources = listOf<String>()
  var excludeRenaming = listOf<String>()
  var targetPackage: String? = null
  var flattenPackages = false
  /** standard or strong; strong adds application control flow, checks, and reporting; VM selection stays explicit. */
  var protection = "standard"
  var controlFlow = false
  var lightweightControlFlow = false
  var controlFlowMode = "inherit"
  var callIndirection = false
  var integerArithmetic = false
  var maxArithmeticOperationsPerMethod = 16
  var prelinkCalls = false
  var transformationReport: String? = null
  var protectionRules = listOf<ProtectionRule>()
  val performance = PerformanceOptions()
  fun performance(action: Action<PerformanceOptions>) = action.execute(performance)
  val controlFlowOptions = ControlFlowOptions(this)
  val calls = CallOptions(this)
  val arithmetic = ArithmeticOptions(this)
  val reports = ReportOptions(this)
  val rules = objects.newInstance(ProtectionRulesOptions::class.java, this)
  fun controlFlow(action: Action<ControlFlowOptions>) = action.execute(controlFlowOptions)
  fun calls(action: Action<CallOptions>) = action.execute(calls)
  fun arithmetic(action: Action<ArithmeticOptions>) = action.execute(arithmetic)
  fun reports(action: Action<ReportOptions>) = action.execute(reports)
  fun rules(action: Action<ProtectionRulesOptions>) = action.execute(rules)
  var integrityPrivateKey: String? = null
  var integrityPublicKey: String? = null
  var integrityKeyBinding: String = "off"
  var chainedKeys: String = "off"
  var splitKeyMaterial: Boolean = false
  val rename = RenameOptions()
  val string = StringOptions(this)
  val number = NumberOptions(this)
  val metadata = MetadataOptions(this)
  val exclude = ExcludeOptions(this)
  val annotations = AnnotationOptions(this)
  val integrity = IntegrityOptions(this)
  val applyMapping = ApplyMappingOptions(this)
  val output = OutputOptions(this)
  val smokeTest = SmokeTestOptions()
  internal val virtualization = VirtualizationOptions()
  fun rename(action: Action<RenameOptions>) = action.execute(rename)
  fun string(action: Action<StringOptions>) = action.execute(string)
  fun number(action: Action<NumberOptions>) = action.execute(number)
  fun metadata(action: Action<MetadataOptions>) = action.execute(metadata)
  /** Groups the `exclude*` lists: `exclude { classes = [...]; resources = [...]; renaming = [...] }`. */
  fun exclude(action: Action<ExcludeOptions>) = action.execute(exclude)
  /** Groups the output-annotation policy: `annotations { keepObfaryn = ...; keep = [...]; strip = [...] }`. */
  fun annotations(action: Action<AnnotationOptions>) = action.execute(annotations)
  /** Groups integrity and key-material knobs: `integrity { privateKey = ...; keyBinding = "key" }`. */
  fun integrity(action: Action<IntegrityOptions>) = action.execute(integrity)
  /** Groups apply-mapping inputs: `applyMapping { from("api.mapping.txt") }`. */
  fun applyMapping(action: Action<ApplyMappingOptions>) = action.execute(applyMapping)
  fun output(action: Action<OutputOptions>) = action.execute(output)
  /** Configures the `smokeTestObfuscatedJar` task; set [SmokeTestOptions.mainClass] to enable it. */
  fun smokeTest(action: Action<SmokeTestOptions>) = action.execute(smokeTest)

  @VirtualizeOptIn
  fun virtualize(action: Action<VirtualizationOptions>) = action.execute(virtualization)
}

/** Registers the `obfaryn` extension and `obfuscateJar` task for Java projects. */
@Suppress("unused")
class ObfarynPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    val platformClasspath = project.configurations.create("obfarynPlatform") {
      it.description = "Platform and transformation package providers used by Obfaryn during obfuscation"
      it.isCanBeConsumed = false
      it.isCanBeResolved = true
      it.attributes.attribute(
        Usage.USAGE_ATTRIBUTE,
        project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME),
      )
    }
    val extension = project.extensions.create("obfaryn", ObfarynExtension::class.java)

    // Parity with the CLI's `list-profiles`: print the profiles selectable via `obfaryn { profile =
    // "..." }`. The built-ins are the same shared `Profiles` the CLI uses; custom ones come from
    // `registerProfile { }` (a platform or convention plugin), read at execution so late registrations
    // during evaluation are included.
    project.tasks.register("obfarynProfiles") { task ->
      task.group = "help"
      task.description = "Lists the profiles selectable with the obfaryn { profile = \"...\" } DSL."
      task.doLast {
        val log = task.logger
        log.lifecycle("Obfaryn profiles (obfaryn { profile = \"NAME\" }); options set after it override the baseline:")
        log.lifecycle("  built-in:")
        Profiles.builtIn.forEach { (name, settings) ->
          log.lifecycle("    $name")
          log.lifecycle("      ${Profiles.describe(settings)}")
        }
        val custom = extension.customProfiles.keys
        if (custom.isEmpty()) {
          log.lifecycle("  registered via registerProfile { }: none in this project")
        } else {
          log.lifecycle("  registered via registerProfile { } (e.g. from a platform or convention plugin):")
          custom.forEach { log.lifecycle("    $it") }
        }
      }
    }

    val assembly = project.extensions.create("obfarynAssembly", ObfarynAssemblyExtension::class.java)
    val assembleTask = project.tasks.register("obfuscateAssembly") { task ->
      task.group = "build"
      task.description = "Obfuscates several subproject JARs in one cross-artifact naming universe (experimental)."
      // The task exists on every project the plugin is applied to; only the project that actually
      // declares artifacts does the work, so a name-based `obfuscateAssembly` invocation skips the rest.
      task.onlyIf { assembly.artifacts.isNotEmpty() }
      // Random strategies and the cross-artifact nature make fingerprinting unreliable.
      task.outputs.upToDateWhen { false }
      task.doLast { runAssembly(project, assembly) }
    }
    project.afterEvaluate {
      for (artifact in assembly.artifacts) {
        // Evaluate the subproject first so its jar/shadowJar task exists before we depend on it;
        // the aggregating project is usually configured before its children.
        if (artifact != project) project.evaluationDependsOn(artifact.path)
        val jar = artifact.tasks.findByName("shadowJar") ?: artifact.tasks.findByName("jar") ?: continue
        assembleTask.configure { it.dependsOn(jar) }
      }
    }
    project.tasks.register("listObfarynExtensions") { task ->
      task.group = "help"
      task.description = "Lists platform and transformation-package providers visible on obfarynPlatform, without obfuscating."
      task.inputs.files(platformClasspath).withPropertyName("obfarynPlatform").withNormalizer(ClasspathNormalizer::class.java)
      task.doLast {
        withExtensionClassLoader(
          platformClasspath.files.map { it.toURI().toURL() }, ObfarynPlugin::class.java.classLoader) {
          ExtensionListing.lines().forEach { project.logger.lifecycle(it) }
        }
      }
    }
    project.plugins.withId("java") {
      project.afterEvaluate {
        val source = (project.tasks.findByName("shadowJar") ?: project.tasks.findByName("jar")) as? AbstractArchiveTask
          ?: return@afterEvaluate
        val outDir = project.provider {
          extension.output.directory?.let(project::file) ?: project.layout.buildDirectory.dir("libs").get().asFile
        }
        val outputFile = project.provider {
          extension.output.file?.let { path ->
            require(path.isNotBlank()) { "output.file must not be blank" }
            return@provider project.file(path)
          }
          val fileName = extension.output.fileName
            ?: (source.archiveFile.get().asFile.name.removeSuffix(".jar") + "-${extension.outputSuffix}.jar")
          require(fileName.isNotBlank() && '/' !in fileName && '\\' !in fileName && fileName.endsWith(".jar")) {
            "output.fileName must be a JAR file name; use output.file for a full path"
          }
          outDir.get().resolve(fileName)
        }
        val mappingFile = project.provider {
          extension.output.mapping?.let(project::file)
            ?: outputFile.get().parentFile.resolve(outputFile.get().name.removeSuffix(".jar") + ".mapping.txt")
        }
        // The engine resolves class hierarchy and frames against the project's dependencies, so the
        // dependency configurations are declared as task inputs rather than only resolved inside the
        // action. That fingerprints them and — because a resolvable Configuration carries the build
        // dependencies of its artifacts — forces a sibling project's JAR (e.g. a `runtimeOnly`
        // dependency the source JAR itself never pulls in) to be built before this task reads it.
        val dependencyConfigurations = project.files(
          listOf("runtimeClasspath", "compileClasspath").mapNotNull(project.configurations::findByName))
        val extraClasspath = project.files(project.provider { extension.classpath.map(project::file) })
        val obfuscateJar = project.tasks.register("obfuscateJar") { task ->
          task.group = "build"
          task.description = "Obfuscates the output of ${source.name}"
          task.dependsOn(source)
          task.inputs.files(platformClasspath).withPropertyName("obfarynPlatform").withNormalizer(ClasspathNormalizer::class.java)
          task.inputs.files(dependencyConfigurations).withPropertyName("obfarynDependencyClasspath").withNormalizer(ClasspathNormalizer::class.java)
          task.inputs.files(extraClasspath).withPropertyName("obfarynExtraClasspath").withNormalizer(ClasspathNormalizer::class.java)
          task.inputs.file(source.archiveFile)
          task.outputs.files(outputFile, mappingFile)
          // Custom strategies and mutable Random instances cannot be fingerprinted reliably.
          task.outputs.upToDateWhen { false }
          task.doLast {
            val input = source.archiveFile.get().asFile.toPath()
            val output = outputFile.get().toPath()
            val mapping = mappingFile.get().toPath()
            val paths = listOf(input, output, mapping).map { it.toAbsolutePath().normalize() }
            require(paths.distinct().size == paths.size) { "Input JAR, output JAR and mapping must use different paths" }
            // Annotation-selected virtualization is only visible after the input JAR is read, so the
            // dependency classpath must be available even when virtualizeMethods is empty. Resolved
            // from the same collections declared as inputs above, whose producing tasks have now run.
            val dependencyClasspath = (dependencyConfigurations.files + extraClasspath.files)
              .map { it.toPath() }.distinct().sortedBy { it.toString() }
            val config = extension.toObfuscationConfig(project, dependencyClasspath)
            val result = withExtensionClassLoader(
              platformClasspath.files.map { it.toURI().toURL() }, ObfarynPlugin::class.java.classLoader) {
              val packages = (if (extension.useDefaultPackage) listOf(StandardPackage(config)) else emptyList()) +
                TransformationPackages.select(extension.packageIds,
                  MapPlatformOptions(extension.platformOptions)
                ) + extension.customPackages
              Obfuscator(config, pipelineConfigurers = extension.pipelineConfigurers.toList(),
                packages = packages, protectedInputs = platformClasspath.files.map { it.toPath() })
                .obfuscate(input, output, mapping)
            }
            project.logger.lifecycle("Obfaryn: ${result.classesLoaded} classes, ${result.stringsEncrypted} strings, ${result.constantsObfuscated} constants; output: $output")
            project.logger.lifecycle("Obfaryn: ${result.branchesObfuscated} branches, ${result.methodsVirtualized} virtualized methods")
            result.transformerReports.forEach { pass ->
              project.logger.lifecycle("Obfaryn ${pass.id}: ${pass.metrics}")
            }
            result.warnings.forEach { project.logger.warn("Obfaryn: $it") }
          }
        }
        project.tasks.register("smokeTestObfuscatedJar", JavaExec::class.java) { task ->
          task.group = "verification"
          task.description = "Runs the obfuscated JAR in a forked JVM (verifies loaded classes and runs smokeTest.mainClass)."
          task.dependsOn(obfuscateJar)
          // Keep the original project JAR off the classpath so the run cannot fall back to the
          // un-obfuscated classes; use the obfuscated JAR plus resolved external dependencies. The
          // runtime classpath is wired as the resolvable Configuration (minus the original JAR) rather
          // than a plain provider of its files: a plain `Provider<Set<File>>` carries no build
          // dependencies, so a sibling project's JAR on the runtime classpath might not be built before
          // the fork starts and the run would fail with NoClassDefFoundError. `FileCollection.minus`
          // preserves the Configuration's build dependencies.
          val runtimeClasspath = project.configurations.findByName("runtimeClasspath")
          task.classpath(
            project.files(outputFile),
            runtimeClasspath?.minus(project.files(source.archiveFile)) ?: project.files(),
            project.provider { extension.smokeTest.additionalClasspath.map(project::file) },
          )
          task.mainClass.set(project.provider { extension.smokeTest.mainClass ?: "" })
          task.argumentProviders.add(CommandLineArgumentProvider { extension.smokeTest.args })
          task.jvmArgumentProviders.add(CommandLineArgumentProvider { extension.smokeTest.jvmArgs })
          // Opt-in: a library with no entry point leaves mainClass null and the task is skipped.
          task.onlyIf { !extension.smokeTest.mainClass.isNullOrBlank() }
          task.doFirst {
            if (extension.smokeTest.mainClass.isNullOrBlank()) return@doFirst
            project.logger.lifecycle("Obfaryn smoke test: running ${extension.smokeTest.mainClass} against ${outputFile.get()}")
          }
        }
      }
    }
  }
}
