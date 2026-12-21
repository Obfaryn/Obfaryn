package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.protection.ProtectionRule
import com.peco2282.obfaryn.api.protection.TransformationBudget
import com.peco2282.obfaryn.api.PlatformConfiguration
import com.peco2282.obfaryn.api.transformer.TransformerReport
import com.peco2282.obfaryn.core.transformer.VirtualizationAnalysisReport
import com.peco2282.obfaryn.core.transformer.VirtualizationSelectionMode
import com.peco2282.obfaryn.api.transformer.StringEncryptionCodec
import com.peco2282.obfaryn.api.transformer.NumberObfuscationStrategy
import com.peco2282.obfaryn.api.transformer.NumberObfuscationSelector
import com.peco2282.obfaryn.transformer.RollingStringEncryptionCodec
import com.peco2282.obfaryn.transformer.DefaultNumberObfuscationStrategy
import com.peco2282.obfaryn.transformer.DefaultNumberObfuscationSelector
import java.nio.file.Path
import java.util.Random

/**
 * Controls handling of the `kotlin.Metadata` annotation.
 *
 * [AUTO] and [PRESERVE] retain metadata and safely rewrite class names, types, JVM signatures,
 * and Kotlin module maps during renaming or relocation. Eligible member names are rewritten together.
 * [STRIP] requests removal throughout the input JAR; exclusions and annotation policies can
 * still prevent removal. Unsupported metadata fails before output.
 *
 * Compatibility follows kotlin-metadata-jvm 2.4.21 readStrict for readable formats from 1.1
 * onward; formats older than 1.4 are upgraded to 1.4 when written. Unknown formats and opaque
 * plugin payloads are rejected. This does not imply testing every Kotlin compiler version.
 */
enum class KotlinMetadataMode { AUTO, PRESERVE, STRIP }

/** STRONG defaults to application-scoped control flow and adds output checks and a virtualization report. */
enum class ProtectionLevel { STANDARD, STRONG }

/**
 * How the integrity digest is coupled to encryption keys.
 *
 * [OFF] and [DETECT] produce byte-identical output to builds without this option: [OFF] adds no
 * binding, [DETECT] keeps only the existing `<clinit>` verification call. [KEY] additionally folds a
 * whole-archive build digest into the standard string-encryption key path (see [KeySeedSource]), so
 * that stripping the integrity check or tampering with the archive corrupts decryption instead of
 * being a single removable call. [KEY] requires integrity keys and is bypassed under [dryRun]
 * (treated as [OFF], since dry runs write no sealed archive to recompute the digest from).
 *
 * This raises the cost of reversal; it does not make it impossible and guarantees no secrecy.
 */
enum class IntegrityKeyBinding { OFF, DETECT, KEY }

/**
 * Chains string-decryption keys to execution order so a decode lifted out of its normal flow
 * recovers the wrong key.
 *
 * `OFF` keeps today's behavior and produces byte-identical output. `LINEAR` threads a hidden,
 * per-method `long` accumulator through each maximal straight-line run of string-decode sites: a
 * site's stored key is baked against the run's build-time-deterministic accumulator value, and the
 * live accumulator is folded back at the call site, so an in-order run recovers the true key while a
 * single site invoked standalone or out of order (as a headless script or a lifted snippet would)
 * gets a corrupted key. `DOMINATOR` (not yet implemented) will extend the chain across basic blocks
 * via a dominator analysis.
 *
 * The OSS accumulator is a synthetic, constant-foldable base; a paid-tier provider folds real
 * decoded/branch values into it so the chain is not statically recoverable. This raises the cost of
 * lifting a single decode; it is not secrecy and does not survive whole-program normalization.
 */
enum class ChainedKeys { OFF, LINEAR, DOMINATOR }

/**
 * Options for one [Obfuscator.obfuscate] invocation.
 *
 * Defaults enable metadata/debug cleanup and conservative literal and name transformations.
 * Regex lists use full matches against original JVM internal names, resource paths, or
 * `owner.method(descriptor)` identities. Keep rules use the syntax described in the README.
 *
 * Application roots combine entrypoint packages with [applicationPackages]. When roots are known
 * and global Kotlin metadata stripping is disabled, classes outside those roots are kept from
 * renaming. [KotlinMetadataMode.AUTO] retains application metadata, as does
 * [KotlinMetadataMode.PRESERVE]. [stripKotlinMetadata] overrides the mode.
 * Package flattening requires class renaming and a non-null, valid [targetPackage]; specifying a
 * target without flattening is rejected. These constraints are checked when obfuscation starts.
 *
 * @property protectionLevel STRONG enables control flow and output checks, and writes an eligibility report.
 *   Virtualization requires explicit selection regardless of protection level.
 * @property stripDebugInfo Remove line numbers, source names, and local variable debug data.
 * @property stripKotlinMetadata Legacy switch to strip Kotlin metadata throughout the JAR;
 *   prefer [kotlinMetadataMode] for new callers.
 * @property kotlinMetadataMode Kotlin metadata retention or removal policy.
 * @property applicationPackages Additional package roots for application-only transformations.
 * @property stringEncryption Encrypt eligible string literals.
 * @property numberObfuscation Transform eligible numeric constants.
 * @property renameClasses Enable conservative class renaming.
 * @property renameMethods Enable method-family and private/static method renaming.
 * @property renameFields Enable eligible field renaming.
 * @property controlFlow Apply keyed dispatch with direct-branch fallback for incompatible methods.
 * @property lightweightControlFlow Enable direct-branch block layout changes instead of keyed dispatch.
 * @property controlFlowMode Explicit run mode; overrides legacy flow flags and the protection-level default.
 * @property callIndirection Encode call targets using constant invokedynamic sites after renaming; requires application roots.
 * @property seed Optional random seed; identical input, settings, seed, and tool version are reproducible.
 * @property platform Platform ID, or `auto` for detection.
 * @property platformOptions String options passed to platform contributions, configuration, and entrypoint discovery.
 * @property keep Explicit class, package, method, and field keep rules.
 * @property reproducible Write deterministic JAR entry ordering and timestamps.
 * @property stripGenericSignatures Remove generic signature attributes.
 * @property stripMethodParameters Remove method parameter-name metadata.
 * @property stripParameterNames Blank the name/message strings baked into `Intrinsics` null checks
 *   and lateinit access errors, so original parameter, expression and property names stop leaking
 *   as plaintext. Opt-in; keep classes that reflect on these exception messages.
 * @property stripDataClassToString Rewrite a Kotlin `data class`'s synthetic `toString()` so its
 *   `makeConcatWithConstants` recipe keeps only argument markers, dropping the original class- and
 *   field-name labels that otherwise survive renaming as plaintext. Field values still render (no
 *   separators); opt-in; keep classes whose `toString()` text is parsed at runtime.
 * @property keepObfuscationAnnotations Keep Obfaryn's own build-time policy annotations
 *   (`com.peco2282.obfaryn.annotations.*`) in the output. They are stripped by default because they
 *   are `BINARY`-retained (invisible at runtime) yet reveal in plaintext which methods were protected.
 *   A coarse toggle; [keepAnnotations] overrides it per annotation.
 * @property keepAnnotations Annotation types (fully-qualified names or descriptors) never stripped
 *   from the output, overriding every strip source including the core default.
 * @property stripAnnotations Additional annotation types (fully-qualified names or descriptors)
 *   stripped from the output. An entry listed in both [keepAnnotations] and this is rejected.
 * @property verifyOutput Validate emitted classes with ASM.
 * @property dryRun Analyze and transform in memory without writing a JAR or mapping.
 * @property classpath External JARs or directories needed for hierarchy and frame resolution.
 * @property recomputeFrames Recalculate StackMap frames; also forced by control flow or selected virtualization.
 *   Unresolved required types cause failure during output generation.
 * @property platformConfiguration Additional keep and virtualization policy rules for this run.
 * @property excludeClasses Full-match class regexes hiding classes from ordinary passes and keeping
 *   their names and members; the renaming pass still rewrites references inside these classes.
 * @property excludeResources Full-match resource-path regexes suppressing resource transformations.
 * @property excludeRenaming Full-match class regexes suppressing name changes only.
 * @property targetPackage Destination for eligible classes when [flattenPackages] is enabled.
 * @property flattenPackages Move eligible renamed classes into [targetPackage].
 * @property virtualizeMethods Full-match method regexes selecting interpreter conversion.
 * @property excludeVirtualization Full-match method regexes taking priority over selection.
 * @property integrityPrivateKey PKCS#8 RSA private key; requires [integrityPublicKey].
 * @property integrityPublicKey X.509 RSA public key embedded in the result.
 * @property integrityKeyBinding Couples the integrity digest to the string-encryption key path.
 *   `OFF`/`DETECT` keep today's behavior; `KEY` binds the key to a whole-archive digest and requires
 *   integrity keys. Bypassed under [dryRun]. See `IntegrityKeyBinding`.
 * @property chainedKeys Chains string-decryption keys to execution order. `OFF` is byte-identical;
 *   `LINEAR` makes a single decode lifted out of its flow recover the wrong key. See `ChainedKeys`.
 * @property splitKeyMaterial Disperse a shipped decryption-key resource across several shards (no
 *   single key resource) and let a provider bind the key to runtime context. `false` is
 *   byte-identical. The standard pipeline ships no key resource, so it is a seam for provider codecs
 *   (e.g. paid-tier `pro:hardened-*`) via `AssemblyContext.keyShards`.
 * @property virtualizationRuntimeGroupSize Maximum methods per same-package runtime group; must be positive.
 * @property virtualizationMode Legacy selection mode; prefer [virtualizationSelectionMode].
 * @property virtualizationReport Optional JSON eligibility-report destination.
 * @property virtualizationSelectionMode Strict failure, eligible-only conversion, or analysis-only mode.
 * @property virtualizationAnalyzeOnly Produce analysis without writing transformed artifacts.
 * @property requiredVirtualized Regexes (over original `owner.name(descriptor)` identities) that must
 * each match at least one selected, eligible method, or the build fails. A guardrail against a core
 * method silently dropping out of virtualization when a selector pattern is renamed/removed or a
 * `@Virtualize` annotation is deleted. Empty by default and has no effect when empty.
 * @property virtualizeFollowLambdas Also virtualize the synthetic bodies of lambdas and SAM
 * conversions created inside a selected method, found by owner analysis over original identities (the
 * `LambdaMetafactory` implementation handle and `EnclosingMethod`-tagged synthetic classes),
 * transitively. This seals logic written inline in a lambda without hand-extracting it to a named
 * method. A lambda is left alone when its enclosing method is not selected (so `@HotPath`/`@NoVirtualize`
 * propagate), when it carries a user exclusion, or when its body calls
 * `com.peco2282.obfaryn.annotations.Obfaryn.noVirtualize()` — the per-lambda opt-out, stripped from
 * output. Off by default; requires virtualization to be enabled.
 * @property virtualizeDecoders Virtualize the injected runtime decoder itself, so the plain, reversible
 * decode routine is no longer present in the shipped bytecode — a tool that recovers values by lifting
 * or emulating the shipped decoder meets a virtual program instead. With the built-in open-source codec
 * this alone does not defeat static recovery (the algorithm is public and the per-site key material
 * stays at the call sites); its value is realized with a non-public codec and key/tweak hiding. v1
 * covers the per-class string decryptor; its existing per-site cache means the interpreter runs only on
 * the first access of each string site, so steady-state cost is unchanged. Requires string encryption;
 * off by default and byte-identical when off.
 * @property stringConstantFields Extract eligible string constant fields before encryption.
 * @property externalizeStrings Store encrypted string payloads in one archive resource read at run
 * time, instead of inline constant-pool entries. Applies only when [stringEncryption] is enabled;
 * off by default and byte-identical to inline encryption when off.
 * @property externalizeNumbers Store selected numeric constants in that same archive resource, read at
 * run time by offset, instead of replacing them with arithmetic expressions. Applies only when
 * [numberObfuscation] is enabled; off by default and byte-identical to arithmetic obfuscation when off.
 * @property floatingPointConstantFields Hoist each selected `float`/`double` literal out of its method
 * body into a synthesized `static final` field read back with a single `GETSTATIC`, moving the
 * per-value obfuscation into a one-time `<clinit>` assignment instead of an inline expression. Keeps a
 * hot, non-virtualizable method at one field read while removing the plaintext literal from its body.
 * Applies only when [numberObfuscation] is enabled and takes effect only where [externalizeNumbers]
 * does not already store the value; off by default and byte-identical to the inline path when off.
 * @property numberConstantFields Extract eligible numeric constant fields before obfuscation.
 * @property stringEncryptionStrategy Paired string encryption and runtime decoder generation.
 * @property numberStrategy Typed numeric expression generation.
 * @property numberSelector Numeric target selection after body policy checks.
 * @property stringRandom Optional string-specific generator; defaults to the run's seeded generator.
 * @property numberRandom Optional number-specific generator; defaults to the run's seeded generator.
 */
data class ObfuscationConfig(
  val stripDebugInfo: Boolean = true,
  val stripKotlinMetadata: Boolean = false,
  val kotlinMetadataMode: KotlinMetadataMode = KotlinMetadataMode.AUTO,
  val applicationPackages: List<String> = emptyList(),
  val stringEncryption: Boolean = true,
  val numberObfuscation: Boolean = true,
  val renameClasses: Boolean = true,
  val renameMethods: Boolean = true,
  val renameFields: Boolean = true,
  val controlFlow: Boolean = false,
  val seed: Long? = null,
  val platform: String = "auto",
  val additionalPlatforms: List<String> = emptyList(),
  val platformOptions: Map<String, String> = emptyMap(),
  val keep: List<String> = emptyList(),
  val reproducible: Boolean = true,
  val stripGenericSignatures: Boolean = false,
  val stripMethodParameters: Boolean = true,
  val stripParameterNames: Boolean = false,
  val stripDataClassToString: Boolean = false,
  val keepObfuscationAnnotations: Boolean = false,
  val keepAnnotations: List<String> = emptyList(),
  val stripAnnotations: List<String> = emptyList(),
  val verifyOutput: Boolean = false,
  /**
   * Opt-in, experimental: also warn (without keeping anything) when a `Class.forName` /
   * `ClassLoader.loadClass` name is built dynamically yet carries a constant application-package
   * fragment. A heuristic with possible false positives; off by default.
   */
  val experimentalReflectionScan: Boolean = false,
  val dryRun: Boolean = false,
  val classpath: List<Path> = emptyList(),
  val recomputeFrames: Boolean = false,
  val platformConfiguration: (PlatformConfiguration.() -> Unit)? = null,
  val excludeClasses: List<String> = emptyList(),
  val excludeResources: List<String> = emptyList(),
  val excludeRenaming: List<String> = emptyList(),
  val targetPackage: String? = null,
  val flattenPackages: Boolean = false,
  val virtualizeMethods: List<String> = emptyList(),
  val excludeVirtualization: List<String> = emptyList(),
  val integrityPrivateKey: Path? = null,
  val integrityPublicKey: Path? = null,
  val integrityKeyBinding: IntegrityKeyBinding = IntegrityKeyBinding.OFF,
  val chainedKeys: ChainedKeys = ChainedKeys.OFF,
  val splitKeyMaterial: Boolean = false,
  val virtualizationRuntimeGroupSize: Int = 8,
  val virtualizationMode: VirtualizationSelectionMode = VirtualizationSelectionMode.STRICT,
  val virtualizationReport: Path? = null,
  val virtualizationSelectionMode: VirtualizationSelectionMode = virtualizationMode,
  val virtualizationAnalyzeOnly: Boolean = false,
  val requiredVirtualized: List<String> = emptyList(),
  val virtualizeFollowLambdas: Boolean = false,
  val virtualizeDecoders: Boolean = false,
  val stringConstantFields: Boolean = true,
  val externalizeStrings: Boolean = false,
  val externalizeNumbers: Boolean = false,
  val floatingPointConstantFields: Boolean = false,
  val numberConstantFields: Boolean = true,
  val stringEncryptionStrategy: StringEncryptionCodec = RollingStringEncryptionCodec(),
  /**
   * When true (and [stringEncryption] is on), each class is encrypted with one codec drawn per class
   * from the bundled set ([stringEncryptionStrategy] plus the other built-in codecs), instead of one
   * codec for the whole archive. A static attack that reimplements one decoder no longer covers every
   * class; the analyst must handle each class's scheme or run the per-class decoder. Baseline (OSS)
   * diversity only -- it does not remove the per-class decoder oracle. Off keeps the single-codec
   * path, byte-identical to builds without the option.
   */
  val diversifyStringCodecs: Boolean = false,
  val numberStrategy: NumberObfuscationStrategy = DefaultNumberObfuscationStrategy(),
  val numberSelector: NumberObfuscationSelector = DefaultNumberObfuscationSelector(),
  val stringRandom: Random? = null,
  val numberRandom: Random? = null,
  val protectionLevel: ProtectionLevel = ProtectionLevel.STANDARD,
  val lightweightControlFlow: Boolean = false,
  /** Encrypt call linkage after renaming using constant invokedynamic call sites; requires application roots. */
  val callIndirection: Boolean = false,
  val integerArithmetic: Boolean = false,
  val maxArithmeticOperationsPerMethod: Int = 16,
  val prelinkCalls: Boolean = false,
  val transformationBudget: TransformationBudget = TransformationBudget(),
  val protectionRules: List<ProtectionRule> = emptyList(),
  val transformationReport: Path? = null,
  /** Explicit run mode; INHERIT derives the mode from the existing flags and protection level. */
  val controlFlowMode: ControlFlowMode = ControlFlowMode.INHERIT,
  /**
   * Prior mapping files whose renames are re-applied to this run (apply-mapping). Each file was
   * produced when an earlier artifact (typically a separately shipped API) was obfuscated; the
   * named artifacts are referenced by this run but not part of it, so they must also be on
   * [classpath]. Their renames are injected as fixed assignments before this run allocates names,
   * so references to those artifacts resolve to the names they were actually given, and this run's
   * own names avoid them. The classes they describe must not also be inputs of this run.
   * See [docs/apply-mapping.md](apply-mapping.md).
   */
  val appliedMappings: List<Path> = emptyList(),
) {
  /** Final run mode before per-method policy; NONE prevents registration of the control-flow pass. */
  val effectiveControlFlowMode: ControlFlowMode
    get() = when {
      controlFlowMode != ControlFlowMode.INHERIT -> controlFlowMode
      lightweightControlFlow -> ControlFlowMode.LIGHT
      controlFlow || protectionLevel == ProtectionLevel.STRONG -> ControlFlowMode.DISPATCH
      else -> ControlFlowMode.NONE
    }

  companion object {
    /** Keeps runtime body transformations disabled; callers can opt in with copy(). */
    @JvmStatic
    fun lightweight(): ObfuscationConfig = ObfuscationConfig(
      stringEncryption = false, numberObfuscation = false,
    )
  }
}

/**
 * Summary returned by [Obfuscator.obfuscate].
 *
 * Counts describe the processed input and transformations. [output] is the requested destination,
 * even in dry-run or analysis-only mode, when no JAR is written. [mapping] is null if no mapping
 * was written; [mappingPreview] contains planned renames during a dry run.
 *
 * @property warnings Compatibility, skipped-transformation, and policy diagnostics.
 * @property virtualizationAnalysis Eligibility details, including rejected methods and reasons.
 * @property classesLoaded Class count immediately after reading the input, before platform contributions.
 * @property resourcesLoaded Resource count immediately after reading the input, including versioned classes.
 * @property transformerReports Reports from executed passes in execution order; absent in analysis-only mode.
 */
data class ObfuscationResult(
  val classesLoaded: Int,
  val resourcesLoaded: Int,
  val platform: String,
  val stringsEncrypted: Int,
  val constantsObfuscated: Int,
  val classesRenamed: Int,
  val methodsRenamed: Int,
  val fieldsRenamed: Int,
  val output: Path,
  val mapping: Path?,
  val warnings: List<String> = emptyList(),
  val mappingPreview: String? = null,
  val branchesObfuscated: Int = 0,
  val methodsVirtualized: Int = 0,
  val virtualizationAnalysis: VirtualizationAnalysisReport? = null,
  val transformerReports: List<TransformerReport> = emptyList(),
)
