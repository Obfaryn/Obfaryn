package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.assembly.*
import com.peco2282.obfaryn.api.transformer.HotPathConstantHardener
import com.peco2282.obfaryn.api.transformer.MappingFormat
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.MappingSource
import com.peco2282.obfaryn.api.transformer.RenamingTransformer
import com.peco2282.obfaryn.core.assembly.OutputTransaction
import com.peco2282.obfaryn.core.mapping.MappingDigest
import com.peco2282.obfaryn.standard.StandardPackage
import com.peco2282.obfaryn.api.MapPlatformOptions
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.PipelineConfigurer
import com.peco2282.obfaryn.api.transformer.TransformationInputs
import com.peco2282.obfaryn.core.annotation.AnnotationBundleExpander
import com.peco2282.obfaryn.core.annotation.AnnotationStripper
import com.peco2282.obfaryn.core.annotation.ObfuscationAnnotationPolicy
import com.peco2282.obfaryn.core.jar.JarReader
import com.peco2282.obfaryn.core.jar.JarWriter
import com.peco2282.obfaryn.core.io.ArtifactPaths.sameFile
import com.peco2282.obfaryn.core.keep.KeepNamePreservation
import com.peco2282.obfaryn.core.keep.KeepRules
import com.peco2282.obfaryn.core.platform.CompositePlatform
import com.peco2282.obfaryn.core.platform.Platforms
import com.peco2282.obfaryn.core.platform.PlatformExtensionApplier
import com.peco2282.obfaryn.core.transformer.*
import com.peco2282.obfaryn.core.protection.*
import com.peco2282.obfaryn.transformer.NumberObfuscationTransformer
import com.peco2282.obfaryn.transformer.linkage.PrelinkRuntimeTransformer
import com.peco2282.obfaryn.api.protection.*
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode
import java.util.jar.Manifest
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.util.*

/**
 * Runs the JAR transformation pipeline with one immutable [config].
 *
 * The pipeline resolves platform and keep policies, analyzes virtualization eligibility,
 * transforms classes in dependency-aware [Transformer.order] order, writes and optionally seals
 * the output, then writes the mapping. Each call reads a fresh archive context.
 *
 * [configurePipeline] edits the selected passes before [pipelineConfigurers] are applied in list
 * order. Disabling a pass does not disable archive loading, platform setup, or output processing.
 * Platform contributions are applied before annotation validation and keep-rule configuration;
 * the configured [ObfuscationConfig.platformConfiguration] callback runs after platform configuration.
 */
class Obfuscator(
  private val config: ObfuscationConfig = ObfuscationConfig(),
  private val jarReader: JarReader = JarReader(),
  private val jarWriter: JarWriter = JarWriter(),
  private val configurePipeline: (TransformerPipeline.() -> Unit)? = null,
  private val pipelineConfigurers: List<PipelineConfigurer> = emptyList(),
  private val packages: List<TransformationPackage>? = null,
  private val protectedInputs: List<Path> = emptyList(),
) {
  /**
   * Uses a custom transformer pipeline instead of the built-in transformation passes.
   * Platform selection, keep-policy setup, JAR output, and reporting still use default settings.
   */
  constructor(
    transformers: List<Transformer>,
    jarReader: JarReader = JarReader(),
    jarWriter: JarWriter = JarWriter()
  ) : this(
    ObfuscationConfig(), jarReader, jarWriter,
  ) {
    customTransformers = transformers
  }

  private var customTransformers: List<Transformer>? = null

  /**
   * Obfuscates [input] into [output] and optionally writes a mapping to [mapping].
   *
   * Input and output must be different paths. Invalid regexes, unsupported selected methods in
   * strict mode, unsafe multi-release references, and missing required keys fail before writing
   * the output. With dry-run or analysis-only settings, the result is returned without a JAR or
   * mapping. A virtualization report may still be written when configured.
   *
   * A dry run still executes transformations and integrity injection in memory; analysis-only
   * mode returns before those steps and before pipeline configuration callbacks. Loaded counts
   * exclude classes and resources subsequently contributed by the platform.
   *
   * If [mapping] is omitted, a sibling `<output-name>.mapping.txt` is written only when the
   * built-in renamer ran and produced changes. An explicit mapping destination is written even
   * when its contents are empty. The JAR (including integrity sealing) and the mapping are staged and
   * published together: a failure restores any previous output and mapping rather than leaving a
   * partial JAR or a JAR without its mapping. This is best-effort (no locking); a killed process can
   * leave `.obfaryn-*` temporary files. Transformation and virtualization reports are written before
   * this step and are not part of it.
   *
   * @return Counts, diagnostics, paths, and optional virtualization analysis.
   * @throws IllegalArgumentException If path, configuration, or policy validation fails.
   * @throws IllegalStateException If a transformation pass fails, with its ID and original cause.
   */
  fun obfuscate(input: Path, output: Path, mapping: Path? = null): ObfuscationResult {
    require(!config.prelinkCalls || config.callIndirection) { "prelinkCalls requires callIndirection" }
    val strong = config.protectionLevel == ProtectionLevel.STRONG
    val defaultMapping = output.resolveSibling(output.fileName.toString().removeSuffix(".jar") + ".mapping.txt")
    val reportPath = config.virtualizationReport ?: if (strong)
      output.resolveSibling(output.fileName.toString().removeSuffix(".jar") + ".virtualization.json") else null
    val destinations = listOfNotNull(
      "Output JAR" to output, "Mapping" to (mapping ?: defaultMapping),
      reportPath?.let { "Virtualization report" to it },
      config.transformationReport?.let { "Transformation report" to it },
    )
    val protectedPaths = listOfNotNull(input, config.integrityPrivateKey, config.integrityPublicKey) +
      config.classpath + config.appliedMappings + protectedInputs
    for ((index, destination) in destinations.withIndex()) {
      val (label, path) = destination
      require(!Files.isDirectory(path) && protectedPaths.none { sameFile(it, path) }) {
        "$label must not overwrite inputs, classpath or keys, or refer to a directory"
      }
      require(destinations.take(index).none { sameFile(it.second, path) }) {
        "$label and other outputs must use different paths"
      }
    }
    val controlFlow = config.effectiveControlFlowMode != ControlFlowMode.NONE
    val classExclusions = config.excludeClasses.map(::Regex)
    val resourceExclusions = config.excludeResources.map(::Regex)
    val renameExclusions = config.excludeRenaming.map(::Regex)
    config.virtualizeMethods.forEach(::Regex)
    RunChecks.requireValidPackageFlattening(config)
    require(Files.isRegularFile(input)) { "Input JAR does not exist: $input" }
    val context = jarReader.read(input)
    val classesLoaded = context.classes.size
    val resourcesLoaded = context.resources.size
    val primary = Platforms.select(config.platform, context)
    val platform = CompositePlatform(
      listOf(primary) + config.additionalPlatforms.map { id ->
        require(id != "auto") { "Additional platforms must be selected explicitly" }
        Platforms.select(id, context)
      })
    val platformOptions = MapPlatformOptions(config.platformOptions)
    val appliedPlatformExtensions = PlatformExtensionApplier.apply(platform, context, platformOptions)
    val bundleStrip = AnnotationBundleExpander.expand(context.classes.values,
      AnnotationBundleExpander.classpathResolver(context.classes, config.classpath))
    ObfuscationAnnotationPolicy.validate(context.classes.values)
    val keep = KeepRules()
    context.namePreservation = KeepNamePreservation(keep)
    config.keep.forEach(keep::add)
    platform.configure(context, platformOptions, keep)
    config.platformConfiguration?.invoke(keep)
    val entrypoints = platform.entrypoints(context, platformOptions).toMutableSet()
    context.resources["META-INF/MANIFEST.MF"]?.let { entry ->
      val manifest = Manifest(entry.data.inputStream())
      for (name in listOf("Main-Class", "Premain-Class", "Agent-Class", "Launcher-Agent-Class")) {
        manifest.mainAttributes.getValue(name)?.let {
          keep.keepClassNameAndPublicMembers(it)
          entrypoints += it.replace('.', '/')
        }
      }
    }
    // (service file, names it pins) so a later, application-scoped pass can warn which of these
    // names renaming must preserve -- evidence a build author can act on when a rename-shaped break
    // traces back to a ServiceLoader lookup.
    val serviceRegistrations = mutableListOf<Pair<String, List<String>>>()
    for ((path, resource) in context.resources) {
      if (path.startsWith("META-INF/services/")) {
        val iface = path.removePrefix("META-INF/services/")
        keep.keepClassNameAndPublicMembers(iface)
        val impls = resource.data.toString(Charsets.UTF_8).lineSequence().map { it.substringBefore('#').trim() }
          .filter { it.isNotEmpty() }.toList()
        impls.forEach(keep::keepClassNameAndPublicMembers)
        serviceRegistrations += path to (listOf(iface) + impls)
      }
    }
    val applicationRoots = (entrypoints.mapNotNull { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) } +
        config.applicationPackages.map { it.replace('.', '/').trimEnd('/') }).filter(String::isNotEmpty).distinct()
    require(!(strong || config.callIndirection || config.integerArithmetic) || applicationRoots.isNotEmpty()) {
      "Strong protection, call indirection and integer arithmetic require an application package or a platform/manifest entrypoint"
    }
    val annotatedNoObfuscationClasses = context.classes.values
      .filter(ObfuscationAnnotationPolicy::noObfuscation).mapTo(linkedSetOf()) { it.name }
    val excludedClasses = (context.classes.keys.filter { name -> classExclusions.any { it.matches(name) } }.toSet() +
      annotatedNoObfuscationClasses +
      (if (config.prelinkCalls && context.hasClass(PrelinkRuntimeTransformer.RUNTIME_NAME)) setOf(PrelinkRuntimeTransformer.RUNTIME_NAME) else emptySet()) + if (strong) context.classes.keys.filter { name ->
        applicationRoots.none { name.startsWith("$it/") }
      }.toSet() else emptySet()).toMutableSet()
    val excludedResources =
      context.resources.keys.filter { name -> resourceExclusions.any { it.matches(name) } }.toMutableSet()
    excludedClasses.forEach(keep::keepClass)
    for (owner in context.classes.values) {
      owner.methods.filter(ObfuscationAnnotationPolicy::noObfuscation)
        .forEach { keep.keepMethod(owner.name, it.name, it.desc) }
      owner.fields.filter(ObfuscationAnnotationPolicy::noObfuscation)
        .forEach { keep.keepField(owner.name, it.name) }
    }
    context.classes.keys.filter { name -> renameExclusions.any { it.matches(name) } }.forEach(keep::keepClass)
    excludedResources.forEach(keep::keepResource)
    val platformVirtualizationExclusions = keep.virtualizationExclusions()
    val selectors = config.virtualizeMethods
    val standardSelected = customTransformers == null && (packages == null || packages.any { it is StandardPackage })
    val virtualizationAnalysis = VirtualizationAnalyzer(
      selectors, config.excludeVirtualization, platformVirtualizationExclusions, config.virtualizeFollowLambdas)
      .analyze(context.classes.values.filter { it.name !in excludedClasses &&
        (standardSelected || config.virtualizationAnalyzeOnly || config.virtualizationSelectionMode == VirtualizationSelectionMode.ANALYZE_ONLY) })
    val virtualizationRequested = virtualizationAnalysis.selected > 0
    // Whether the user asked for virtualization at all (vs. how many methods were selected): used to
    // warn when explicit selectors matched nothing, a case virtualizationRequested (selected > 0) hides.
    val virtualizationConfigured = selectors.isNotEmpty()
    reportPath?.let(virtualizationAnalysis::write)
    val analyzeOnly = config.virtualizationAnalyzeOnly || config.virtualizationSelectionMode == VirtualizationSelectionMode.ANALYZE_ONLY
    val selectionMode = config.virtualizationSelectionMode
    val virtualizationWarnings = virtualizationAnalysis.requireEligible(
      if (analyzeOnly) VirtualizationSelectionMode.ANALYZE_ONLY else selectionMode)
    if (analyzeOnly) {
      appliedPlatformExtensions.cleanup()
      return ObfuscationResult(classesLoaded, resourcesLoaded, platform.id, 0, 0, 0, 0, 0,
        output, null, virtualizationWarnings, virtualizationAnalysis = virtualizationAnalysis)
    }
    require((config.integrityPrivateKey == null) == (config.integrityPublicKey == null)) {
      "Both integrityPrivateKey and integrityPublicKey are required"
    }
    val warnings = ReflectionScanner.scan(
      context, keep, applicationRoots, config.experimentalReflectionScan).toMutableList()
    // Computed now (annotations present, original names) but only emitted after the pipeline runs, so
    // a pass that hardens @HotPath constants (via HotPathConstantHardener) can suppress the leaks it
    // covered; what remains reflects what actually ships.
    val hotPathLeaks = HotPathLeakScanner.scan(
      context, applicationRoots, config.stringEncryption, config.numberObfuscation)
    // High-value numeric constants that the default (foldable) number scheme leaves recoverable by
    // constant folding. Scanned now (original names/annotations); emitted after the pipeline, once we
    // know whether the active strategy is fold-resistant and whether the values were externalized.
    val foldableNumbers = if (config.numberObfuscation)
      FoldableNumberLeakScanner.scan(context, applicationRoots)
    else FoldableNumberLeakScanner.Finding(emptyList(), emptyList(), null)
    if (virtualizationRequested) warnings += virtualizationWarnings
    val stripAllMetadata = config.stripKotlinMetadata || config.kotlinMetadataMode == KotlinMetadataMode.STRIP
    warnings += MultiReleaseGuard.check(context.resources, applicationRoots, stripAllMetadata)
    if (applicationRoots.isNotEmpty() && !stripAllMetadata) {
      for (node in context.classes.values) {
        if (applicationRoots.none { node.name.startsWith("$it/") }) keep.keepClass(node.name)
      }
    }
    val metadataClasses = context.classes.values.filter(keep::kotlinClass).map { it.name }
    warnings += RunChecks.metadataAndSignatureWarnings(stripAllMetadata, metadataClasses.size, context.resources.keys)
    // Evidence-bearing diagnostic for the resource-based reference the renamer must honour: a service
    // file names its provider classes by string, so they are kept. Warn only for APPLICATION classes
    // actually in this archive (a fat JAR's bundled-library services are not actionable and would be
    // noise), naming the source file, the pinned targets and the lever to let them rename.
    for ((path, names) in serviceRegistrations) {
      val pinned = names.map { it.replace('.', '/') }
        .filter { internal -> context.classes.containsKey(internal) && applicationRoots.any { internal.startsWith("$it/") } }
      if (pinned.isNotEmpty()) warnings +=
        "Service registration $path pins ${pinned.sorted()} (kept so ServiceLoader still resolves them); " +
          "exclude the resource to let them rename."
    }
    val random = Random(config.seed ?: SecureRandom().nextLong())
    val keySources = RunKeySources.allocate(config, context, random)
    context.transformationInputs = object : TransformationInputs {
      override fun isApplicationClass(internalName: String) =
        applicationRoots.any { (context.originalClassNames[internalName] ?: internalName).startsWith("$it/") }
      override fun keepConstant(owner: String, field: String) = keep.field(owner, field)
      override fun methodIdentity(owner: ClassNode, method: MethodNode) =
        context.originalMethodIdentities[owner.name + "." + method.name + method.desc]
          ?: (owner.name + "." + method.name + method.desc)
    }
    context.transformationPolicy = FeaturePolicy(context.transformationPolicy, config.transformationBudget,
      config.protectionRules, context.transformationInputs::methodIdentity)
    // Fail invalid annotation budgets before emitting any transformed artifact.
    for (owner in context.classes.values) for (method in owner.methods) context.transformationPolicy.budget(owner, method)
    val processors = mutableListOf<OutputProcessor>()
    val assembly = object : AssemblyContext {
      override val input = input
      override val output = output
      override val reproducible = config.reproducible
      override fun protectInput(path: Path) {
        require(destinations.none { sameFile(path, it.second) }) { "Artifacts must not overwrite package inputs: $path" }
      }
      override fun excludeClass(internalName: String) { excludedClasses += internalName; keep.keepClass(internalName) }
      override fun excludeResource(path: String) { excludedResources += path; keep.keepResource(path) }
      override val context = context
      override val configuration = keep
      override val options = platformOptions
      override val applicationPackages = applicationRoots
      override val classpath = config.classpath
      override val random = random
      override fun outputProcessor(processor: OutputProcessor) { processors += processor }
      override val keySeed = keySources.keySeed
      override val keyChain = keySources.keyChain
      override val keyShards = keySources.keyShards
    }
    val orderedPipeline = TransformerPipeline().apply {
      if (customTransformers != null) customTransformers!!.forEach(::add)
      else (packages ?: listOf(StandardPackage(config, keep, virtualizationRequested))).forEach { it.configure(assembly, this) }
      platform.extensions().filterIsInstance<PlatformPackages>().flatMap { it.packages(context, platformOptions) }
        .forEach { it.configure(assembly, this) }
      configurePipeline?.invoke(this)
      pipelineConfigurers.forEach { it.configure(this) }
    }.ordered()
    val transformerReports = PipelineExecutor().execute(context, orderedPipeline, excludedClasses, excludedResources,
      config.transformationReport != null)
    val renamer = orderedPipeline.filterIsInstance<RenamingTransformer>().singleOrNull()
    val mappingText = renamer?.mappingText().orEmpty()
    fun count(id: String) = (transformerReports.firstOrNull { it.id == id }?.metrics?.get("transformed") ?: 0L).toInt()
    config.transformationReport?.let { TransformationReportWriter.write(it, transformerReports) }
    // Rewrite the virtualization report once the transform is done so build-time skips (methods that
    // passed eligibility but whose encoded program overflowed the constant-pool limit) appear in the
    // JSON, not only in the transformer warnings. The pre-transform write above still covers analyze
    // -only runs and a strict-mode abort.
    val virtualizationSkips = orderedPipeline.filterIsInstance<VirtualizationTransformer>()
      .singleOrNull()?.oversizeSkips.orEmpty()
    if (reportPath != null && virtualizationSkips.isNotEmpty())
      virtualizationAnalysis.copy(skipped = virtualizationSkips).write(reportPath)
    warnings += transformerReports.flatMap { it.warnings }
    // Emit the @HotPath constant-leak warnings for only the classes no pass hardened. A
    // HotPathConstantHardener (e.g. an extension's constant-hoist pass) declares the owners it fully
    // covered; the host never names or depends on any such pass, only this neutral capability.
    val hotPathHardened = orderedPipeline.filterIsInstance<HotPathConstantHardener>()
      .flatMapTo(HashSet()) { it.hardenedHotPathOwners }
    warnings += hotPathLeaks.filterNot { it.owner in hotPathHardened }.map { it.message }
    // Emit the foldable-number advisory only when the active strategy is not fold-resistant and the
    // values were not externalized; a Pro keyed strategy or --externalize-numbers removes the fold.
    val numberPass = orderedPipeline.filterIsInstance<NumberObfuscationTransformer>().firstOrNull()
    if (!foldableNumbers.isEmpty && !config.externalizeNumbers &&
      numberPass != null && !numberPass.strategyFoldResistant) {
      warnings += FoldableNumberLeakScanner.message(foldableNumbers)
    }
    // A renamed application class whose original name survives in a retained config/descriptor
    // resource is a dangling reference the keep machinery above does not cover; warn so the author
    // can add a keep rule. Scoped to application classes that actually changed name.
    val renamedApplicationClasses = (renamer?.classMapping ?: emptyMap())
      .filter { (original, renamed) -> original != renamed && applicationRoots.any { original.startsWith("$it/") } }
    warnings += ResourceReferenceScanner.scan(
      context.resources.filterKeys { it !in excludedResources }.mapValues { it.value.data },
      renamedApplicationClasses)
    AnnotationStripper.strip(context.classes.values, AnnotationStripper.decider(
      config.keepObfuscationAnnotations, config.keepAnnotations, config.stripAnnotations,
      bundleStrip = bundleStrip))
    processors.forEach { it.beforeWrite(context) }
    if (count(StandardPassIds.VIRTUALIZATION) == 0) {
      if (virtualizationRequested)
        warnings += "No methods virtualized: selectors matched ${virtualizationAnalysis.selected} methods, but none were eligible"
      else if (virtualizationConfigured)
        warnings += "No methods virtualized: selectors matched no non-excluded methods"
    }
    appliedPlatformExtensions.cleanup()
    val renameExecuted = renamer != null
    val mappingOutput = if (config.dryRun) null else mapping
      ?: if (renameExecuted && mappingText.isNotEmpty())
        output.resolveSibling(output.fileName.toString().removeSuffix(".jar") + ".mapping.txt") else null
    // The JAR (and the mapping that records its digest) are staged and published together: a failure
    // while writing, verifying, sealing or writing the mapping restores any previous output instead of
    // leaving a partial JAR or a JAR without its mapping.
    val transaction = OutputTransaction()
    try {
      if (!config.dryRun) {
        jarWriter.write(
          context, transaction.stage(output), config.reproducible, config.verifyOutput || strong,
          config.recomputeFrames || controlFlow || virtualizationRequested ||
            orderedPipeline.any { it.requiresFrameRecomputation }, config.classpath,
          nonStandardTransformerIds = orderedPipeline.map { it.id }.filter { it !in StandardPassIds.all },
        )
        transaction.commit()
        processors.forEach { it.afterWrite(output) }
      }
      if (mappingOutput != null) {
        // Record this output JAR's digest as a provenance source so a later run that re-applies this
        // mapping can detect being pointed at a different build of this artifact. The output on disk is
        // already the final (sealed) artifact at this point. An empty mapping anchors nothing.
        val text = if (mappingText.isEmpty()) mappingText else MappingFormat.render(
          MappingFormat.parse(mappingText).let { model ->
            model.copy(sources = model.sources + MappingSource(output.fileName.toString(), MappingDigest.of(output)))
          }
        )
        Files.write(transaction.stage(mappingOutput), text.toByteArray())
        transaction.commit()
      }
      transaction.finish()
    } catch (failure: Throwable) {
      transaction.rollback(failure)
      throw failure
    }
    return ObfuscationResult(
      classesLoaded, resourcesLoaded, platform.id,
      count(StandardPassIds.STRING_ENCRYPTION), count(StandardPassIds.NUMBER_OBFUSCATION),
      renamer?.classMapping?.size ?: 0, renamer?.methodMapping?.size ?: 0, renamer?.fieldMapping?.size ?: 0,
      output, mappingOutput, warnings,
      if (config.dryRun) mappingText else null,
      count(StandardPassIds.CONTROL_FLOW), count(StandardPassIds.VIRTUALIZATION), virtualizationAnalysis, transformerReports
    )
  }
}
