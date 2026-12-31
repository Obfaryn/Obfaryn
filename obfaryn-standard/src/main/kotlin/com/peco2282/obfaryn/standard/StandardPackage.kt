package com.peco2282.obfaryn.standard

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.PlatformOptions
import com.peco2282.obfaryn.api.assembly.*
import com.peco2282.obfaryn.api.transformer.*
import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.core.*
import com.peco2282.obfaryn.core.annotation.ObfuscationAnnotationPolicy
import com.peco2282.obfaryn.core.integrity.IntegrityKeyBindingSource
import com.peco2282.obfaryn.core.integrity.IntegrityProtection
import com.peco2282.obfaryn.core.keep.KeepRules
import com.peco2282.obfaryn.core.rename.RenameTransformer
import com.peco2282.obfaryn.core.transformer.*
import com.peco2282.obfaryn.transformer.*
import com.peco2282.obfaryn.transformer.arithmetic.IntegerArithmeticTransformer
import com.peco2282.obfaryn.transformer.linkage.PrelinkRuntimeTransformer
import java.nio.file.Path

/** Optional standard recipe; users may replace it entirely with their own API-only recipe. */
class StandardPackage internal constructor(
  private val config: ObfuscationConfig,
  private val preparedKeep: KeepRules?,
  private val selectedVirtualization: Boolean?,
  // Per-artifact constant-store namespace for a cross-artifact assembly: null for a single-artifact run
  // (and the first store-externalizing artifact), so output stays byte-identical; a distinct token for
  // every further externalizing artifact so their stores do not shadow each other on a shared loader.
  private val constantStoreNamespace: String? = null,
) : TransformationPackage {
  constructor(config: ObfuscationConfig = ObfuscationConfig()) : this(config, null, null)
  override fun configure(context: AssemblyContext, registry: TransformerRegistry) {
    require(!config.prelinkCalls || config.callIndirection) { "prelinkCalls requires callIndirection" }
    val keep = preparedKeep ?: KeepRules().also {
      context.configuration.applyTo(it)
      config.keep.forEach(it::add)
    }
    require((config.integrityPrivateKey == null) == (config.integrityPublicKey == null)) {
      "Both integrityPrivateKey and integrityPublicKey are required"
    }
    require(!config.virtualizationAnalyzeOnly && config.virtualizationSelectionMode != VirtualizationSelectionMode.ANALYZE_ONLY) {
      "Use the configured Obfuscator facade for analysis-only execution"
    }
    val random = context.random
    val input = context.context
    val exclusions = keep.virtualizationExclusions()
    // Integrity key binding (KEY mode): the host allocated the source (helper name + per-build secret)
    // and exposes it here, so the string key path and any extension share one source. Null under
    // OFF/DETECT or dry-run, leaving behavior byte-identical to builds without the option.
    val keySeedSource = context.keySeed as? IntegrityKeyBindingSource
    // External-storage mode routes constants into one shared store (materialized as a resource by
    // ConstantStoreMaterializer) instead of inline constant-pool entries. Per kind: strings move the
    // encrypted payload, numbers the value. Null keeps the inline path, so output is byte-identical
    // to builds without the option.
    val externalStrings = config.stringEncryption && config.externalizeStrings
    val externalNumbers = config.numberObfuscation && config.externalizeNumbers
    val constantStore = ConstantBlobBuilder().takeIf { externalStrings || externalNumbers }
    // OSS-1: a platform provider may enable decoder virtualization via platformOptions even when the
    // public gradle plugin is in a composite build (see docs/assembly); honor both sources.
    val virtualizeDecoders = config.stringEncryption && (config.virtualizeDecoders ||
      config.platformOptions["virtualize-decoders"]?.toBoolean() == true)
    // Shared registry: the string pass records each injected decryptor's identity here, and the
    // decoder-virtualization pass (a later order, before renaming) virtualizes exactly those.
    val decoderTargets = if (virtualizeDecoders) mutableSetOf<String>() else null
    // Baseline codec diversity (opt-in): draw one codec per class from the configured strategy plus the
    // other built-in codecs, so one reimplemented decoder does not cover the whole archive. distinctBy
    // keeps the default (Rolling strategy) from pairing with itself. Null keeps the single-codec path.
    val codecPool = if (config.stringEncryption && config.diversifyStringCodecs)
      listOf(config.stringEncryptionStrategy, RollingStringEncryptionCodec(), XorStringEncryptionCodec())
        .distinctBy { it::class }
    else null
    val strings = StringEncryptionTransformer(
      config.stringRandom ?: random, config.stringEncryptionStrategy, keySeedSource, context.keyChain)
      .also {
        it.codecPool = codecPool
        it.constantStore = constantStore?.takeIf { externalStrings }
        it.decoderTargets = decoderTargets
      }
    val numbers = NumberObfuscationTransformer(config.numberRandom ?: random, config.numberStrategy, config.numberSelector)
      .also {
        it.constantStore = constantStore?.takeIf { externalNumbers }
        it.floatingPointFields = config.floatingPointConstantFields
      }
    val hasScope = context.applicationPackages.isNotEmpty()
    require(!(config.protectionLevel == ProtectionLevel.STRONG || config.callIndirection || config.integerArithmetic) || hasScope) {
      "Strong protection, call indirection and integer arithmetic require application scope"
    }
    val excluded = input.classes.keys.filterTo(linkedSetOf()) { name ->
      config.excludeClasses.any { Regex(it).matches(name) } ||
        ObfuscationAnnotationPolicy.noObfuscation(input.classes.getValue(name)) ||
        (config.protectionLevel == ProtectionLevel.STRONG && !input.transformationInputs.isApplicationClass(name)) ||
        (config.prelinkCalls && name == PrelinkRuntimeTransformer.RUNTIME_NAME)
    }
    excluded.forEach { context.excludeClass(it); keep.keepClass(it) }
    // Also honor a platform provider that enables follow-virtualization via platformOptions, since a
    // composite build may keep the public gradle plugin while replacing this module (see docs/assembly).
    val followLambdas = config.virtualizeFollowLambdas ||
      config.platformOptions["virtualize-follow-lambdas"]?.toBoolean() == true
    val analysis = if (selectedVirtualization == null) VirtualizationAnalyzer(
      config.virtualizeMethods, config.excludeVirtualization, exclusions, followLambdas).analyze(input.classes.values.filter { it.name !in excluded }) else null
    analysis?.requireEligible(config.virtualizationSelectionMode)
    analysis?.requireVirtualized(config.requiredVirtualized)
    val virtualizationRequested = selectedVirtualization ?: (analysis!!.selected > 0)

    for (name in input.resources.keys) if (config.excludeResources.any { Regex(it).matches(name) }) context.excludeResource(name)
    if (hasScope && !config.stripKotlinMetadata && config.kotlinMetadataMode != KotlinMetadataMode.STRIP)
      input.classes.keys.filterNot { input.transformationInputs.isApplicationClass(it) }.forEach(keep::keepClass)
    for (name in input.classes.keys) if (config.excludeRenaming.any { Regex(it).matches(name) }) keep.keepClass(name)
    config.integrityPrivateKey?.let { privateKey ->
      context.protectInput(privateKey)
      context.protectInput(config.integrityPublicKey!!)
      val integrity = IntegrityProtection(privateKey, config.integrityPublicKey)
      context.outputProcessor(object : OutputProcessor {
        override fun beforeWrite(context: ObfuscationContext) { integrity.inject(context, excluded, random, keySeedSource) }
        override fun afterWrite(output: Path) {
          keySeedSource?.let { integrity.bakeKeySeed(output, it, context.reproducible) }
          integrity.seal(output, context.reproducible)
        }
      })
    }
    if (preparedKeep == null) keep.applyTo(context.configuration)
    val rename = RenameTransformer(config.copy(classpath = context.classpath), keep)
    if (preparedKeep == null) rename.warnings += ReflectionScanner.scan(input, keep)
    val passes = listOfNotNull(
      SerialVersionTransformer(input.classes, context.classpath),
      // `java.nio.file.Path` implements `Iterable<Path>`, so `List<Path> + aPath` resolves to
      // Kotlin's `plus(Iterable<T>)` overload and silently explodes the single path into its
      // filesystem segments (e.g. "/tmp/x/input.jar" -> ["tmp", "x", "input.jar"]) instead of
      // appending it whole. Wrapping in `listOf(...)` forces the single-element `plus(T)` overload.
      // Without this, BridgeRegistry's classpath-based lookup for any external/JDK class a
      // virtualized method references (anything not already in this run's own class map) throws
      // a confusing NoSuchFileException instead of resolving it or falling back cleanly.
      VirtualizationTransformer(config.virtualizeMethods, random, config.virtualizationRuntimeGroupSize,
        config.virtualizationSelectionMode, context.classpath + listOf(context.input), config.excludeVirtualization, exclusions,
        followLambdas = followLambdas)
        .takeIf { virtualizationRequested },
      MetadataStripTransformer(stripDebugInfo = config.stripDebugInfo,
        stripKotlinMetadata = config.stripKotlinMetadata || config.kotlinMetadataMode == KotlinMetadataMode.STRIP,
        stripGenericSignatures = config.stripGenericSignatures, stripMethodParameters = config.stripMethodParameters)
        .takeIf { config.stripDebugInfo || config.stripKotlinMetadata || config.kotlinMetadataMode == KotlinMetadataMode.STRIP ||
          config.stripGenericSignatures || config.stripMethodParameters },
      NullCheckMessageTransformer().takeIf { config.stripParameterNames },
      DataClassToStringTransformer().takeIf {
        // Also honored via a platformOptions flag so a host that pins an older gradle-plugin shell
        // (which lacks the DSL property) but substitutes this module can still enable the pass.
        config.stripDataClassToString || config.platformOptions["strip-data-class-tostring"].toBoolean()
      },
      ConstantFieldTransformer(strings = config.stringEncryption && config.stringConstantFields,
        numbers = config.numberObfuscation && config.numberConstantFields).takeIf { hasScope &&
        (config.stringEncryption && config.stringConstantFields || config.numberObfuscation && config.numberConstantFields) },
      strings.takeIf { config.stringEncryption },
      decoderTargets?.let { DecoderVirtualizationTransformer(it, random,
        config.virtualizationRuntimeGroupSize, context.classpath + listOf(context.input)) },
      constantStore?.let { ConstantStoreMaterializer(it, constantStoreNamespace) },
      numbers.takeIf { config.numberObfuscation },
      IntegerArithmeticTransformer(random, config.maxArithmeticOperationsPerMethod).takeIf { config.integerArithmetic },
      ControlFlowTransformer(random, config.effectiveControlFlowMode == ControlFlowMode.LIGHT)
        .takeIf { config.effectiveControlFlowMode != ControlFlowMode.NONE },
      rename.takeIf { config.renameClasses || config.renameMethods || config.renameFields },
      CallIndirectionTransformer(random, config.prelinkCalls) { name -> input.transformationInputs.isApplicationClass(name) }
        .takeIf { config.callIndirection },
      PrelinkRuntimeTransformer().takeIf { config.prelinkCalls },
    )
    passes.forEach(registry::add)
  }
}

/** Discovered only when explicitly selected by name. Default frontend configuration is supplied separately. */
class StandardPackageProvider : TransformationPackageProvider {
  override val id = "standard"
  override fun create(options: PlatformOptions) = StandardPackage()
}
