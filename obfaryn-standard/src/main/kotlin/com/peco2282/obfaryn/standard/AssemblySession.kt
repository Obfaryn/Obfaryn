package com.peco2282.obfaryn.standard

import com.peco2282.obfaryn.api.MapPlatformOptions
import com.peco2282.obfaryn.api.assembly.AssemblyArtifact
import com.peco2282.obfaryn.api.assembly.AssemblyContext
import com.peco2282.obfaryn.api.assembly.AssemblyResult
import com.peco2282.obfaryn.api.assembly.OutputProcessor
import com.peco2282.obfaryn.api.assembly.PlatformPackages
import com.peco2282.obfaryn.api.assembly.TransformationPackage
import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.transformer.MappingFormat
import com.peco2282.obfaryn.api.transformer.MappingSource
import com.peco2282.obfaryn.api.transformer.PipelineConfigurer
import com.peco2282.obfaryn.api.transformer.RenamingTransformer
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.TransformationInputs
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.TransformerReport
import com.peco2282.obfaryn.api.context.ResourceEntry
import com.peco2282.obfaryn.bytecode.MethodMetrics
import com.peco2282.obfaryn.core.KotlinMetadataMode
import com.peco2282.obfaryn.core.MultiReleaseGuard
import com.peco2282.obfaryn.core.ProtectionLevel
import com.peco2282.obfaryn.core.transformer.VirtualizationAnalyzer
import com.peco2282.obfaryn.core.transformer.VirtualizationTransformer
import com.peco2282.obfaryn.core.RunChecks
import com.peco2282.obfaryn.core.RunKeySources
import com.peco2282.obfaryn.core.ObfuscationConfig
import com.peco2282.obfaryn.core.PipelineExecutor
import com.peco2282.obfaryn.core.ReflectionScanner
import com.peco2282.obfaryn.core.ResourceReferenceScanner
import com.peco2282.obfaryn.core.TransformationPackages
import com.peco2282.obfaryn.core.TransformerPipeline
import com.peco2282.obfaryn.core.annotation.AnnotationBundleExpander
import com.peco2282.obfaryn.core.annotation.AnnotationStripper
import com.peco2282.obfaryn.core.annotation.ObfuscationAnnotationPolicy
import com.peco2282.obfaryn.core.assembly.ArtifactSplitter
import com.peco2282.obfaryn.core.assembly.AssemblyPaths
import com.peco2282.obfaryn.core.assembly.OutputTransaction
import com.peco2282.obfaryn.core.assembly.ProgramUnion
import com.peco2282.obfaryn.core.assembly.WholeProgramView
import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.core.io.ArtifactPaths
import com.peco2282.obfaryn.core.jar.JarReader
import com.peco2282.obfaryn.core.jar.JarWriter
import com.peco2282.obfaryn.core.keep.KeepNamePreservation
import com.peco2282.obfaryn.core.keep.KeepRules
import com.peco2282.obfaryn.core.mapping.MappingDigest
import com.peco2282.obfaryn.core.protection.TransformationReportWriter
import com.peco2282.obfaryn.core.platform.CompositePlatform
import com.peco2282.obfaryn.core.platform.PlatformExtensionApplier
import com.peco2282.obfaryn.core.platform.Platforms
import com.peco2282.obfaryn.core.protection.FeaturePolicy
import com.peco2282.obfaryn.core.rename.RenameTransformer
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.util.Random
import java.util.jar.Manifest

/**
 * One artifact of a cross-artifact assembly: its paths, its stable id, and its own body-pass
 * [ObfuscationConfig] (platform selection, string/number/control-flow choices, flags, body seed).
 *
 * The config's renaming switches are not used here — renaming is decided once for the whole program
 * by [AssemblySession.renameConfig], not per artifact. Everything else applies per artifact, including
 * the work that follows renaming (`callIndirection`/`prelinkCalls`, integrity sealing). `dryRun` is
 * rejected: an assembly has no preview mode.
 *
 * Body-pass package selection is per artifact, mirroring single-artifact `obfuscate`: [noDefaultPackage]
 * starts this artifact from an empty pipeline instead of the standard recipe, and [packageIds] names
 * additional provider-supplied packages (resolved on the host/extension classloader). [customPackages]
 * are recipes the host already holds, run after those, and [pipelineConfigurers] edit the finished
 * pipeline last. Like any stateful recipe they must not be shared between modules unless they keep no
 * state across runs. The global rename runs regardless: a renamer that any of them registers is not run,
 * which is reported as a warning.
 */
data class AssemblyModule(
  override val stableId: String,
  override val input: Path,
  override val output: Path,
  val config: ObfuscationConfig = ObfuscationConfig(),
  val packageIds: List<String> = emptyList(),
  val noDefaultPackage: Boolean = false,
  val customPackages: List<TransformationPackage> = emptyList(),
  val pipelineConfigurers: List<PipelineConfigurer> = emptyList(),
) : AssemblyArtifact

private class AssemblyRun(
  override val outputs: Map<String, Path>,
  override val mapping: String,
  override val reports: Map<String, List<TransformerReport>>,
  override val warnings: Map<String, List<String>>,
) : AssemblyResult

/**
 * Obfuscates several artifacts in a single naming universe so cross-artifact references survive.
 *
 * Names are global and owned by the session: one keep set, one hierarchy, one rename, one mapping.
 * Bodies, resources and I/O are local to each artifact. The run has four phases over a shared
 * [KeepRules]:
 *
 * - **Phase A (per artifact):** read the JAR, run platform detection/configuration against the
 *   whole-program view, collect manifest/service/platform keep rules, and run every pass that its
 *   pipeline orders *before* renaming.
 * - **Phase B (once):** union every artifact's classes into one [ProgramUnion] and run a single
 *   [RenameTransformer] over it, producing the global mapping.
 * - **Phase C (per artifact):** split the renamed union back out by origin into the artifact's own
 *   context, remap its `module-info`, run the passes its pipeline orders *after* renaming, then the
 *   output processors' `beforeWrite` -- so both see final names, as in a single-artifact run.
 * - **Phase D:** write every JAR to staging, publish them together, and run `afterWrite`.
 *
 * A failure restores every previous output (best effort, see [OutputTransaction]). This is not the
 * distribution model where an obfuscated API is shipped and rebuilt later; it requires every artifact
 * to be present at assembly time.
 *
 * @param modules the artifacts to assemble, in any order; ids must be unique and non-blank.
 * @param renameConfig the session-wide rename settings (class/method/field renaming, package
 *   flattening and target, rename seed, application-package roots) and the external [classpath] for
 *   hierarchy and frame resolution. Sibling artifacts must not appear on this classpath: they are in
 *   the union already.
 */
class AssemblySession(
  private val modules: List<AssemblyModule>,
  private val renameConfig: ObfuscationConfig = ObfuscationConfig(),
  /** Where the cross-artifact mapping is published with the JARs and reports, or null to only return it. */
  private val mappingOutput: Path? = null,
) {
  init {
    require(modules.isNotEmpty()) { "An assembly needs at least one artifact" }
    require(modules.all { it.stableId.isNotBlank() }) { "Every artifact needs a non-blank stableId" }
    require(modules.map { it.stableId }.distinct().size == modules.size) { "Artifact stableIds must be unique" }
    for (module in modules) {
      require(!module.config.dryRun) {
        "Artifact '${module.stableId}': dryRun is not supported in a cross-artifact assembly, which always writes its outputs"
      }
    }
  }

  /**
   * The per-artifact constant-store namespace token, for artifacts that externalize string/number
   * constants. Every such artifact would otherwise write the same fixed store resource and inject a
   * reader of the same name, which collide on a shared class loader (the first archive's store wins for
   * all). The first externalizing artifact keeps the canonical name and path (so a one-externalizer
   * assembly is byte-identical to the single-artifact path); each further one gets a distinct token so
   * [com.peco2282.obfaryn.transformer.ConstantStoreMaterializer] materializes an independent store.
   */
  private val constantStoreNamespaces: Map<String, String> =
    modules.filter { it.config.externalizeStrings || it.config.externalizeNumbers }
      .drop(1).mapIndexed { index, module -> module.stableId to (index + 1).toString() }.toMap()

  /** Every dependency outside the program: the session's plus those only one artifact names. */
  private val externalClasspath = (renameConfig.classpath + modules.flatMap { it.config.classpath }).distinct()
    .filterNot { path -> modules.any { ArtifactPaths.sameFile(it.input, path) } }

  /**
   * Stands in for the global rename in an artifact's pipeline that registers no renamer of its own
   * (renaming switched off for it, or a custom recipe), so ordering relative to it still resolves.
   */
  private object GlobalRename : Transformer {
    override val id = StandardPassIds.RENAME
    override val order = 40
    override fun transform(context: com.peco2282.obfaryn.api.ObfuscationContext) = Unit
  }

  /** What phase A prepared for one artifact and the later phases continue with. */
  private class Prepared(
    val module: AssemblyModule,
    val context: ObfuscationContext,
    val roots: List<String>,
    val excludedClasses: Set<String>,
    val excludedResources: Set<String>,
    val baseline: Map<String, MethodMetrics>,
    val postRenamePasses: List<Transformer>,
    val processors: List<OutputProcessor>,
    val virtualizationReport: String?,
    val recomputeFrames: Boolean,
    val warnings: MutableList<String>,
    val reports: MutableList<TransformerReport>,
    val stripAnnotations: (String) -> Boolean,
    val cleanup: () -> Unit,
  )

  /** The artifact's virtualization report path: explicit, or beside the output under strong protection (as in a single run). */
  private fun virtualizationReportPath(module: AssemblyModule): Path? = module.config.virtualizationReport
    ?: if (module.config.protectionLevel == ProtectionLevel.STRONG)
      module.output.resolveSibling(module.output.fileName.toString().removeSuffix(".jar") + ".virtualization.json") else null

  fun run(): AssemblyResult {
    RunChecks.requireValidPackageFlattening(renameConfig)
    // Phase 0: validate the whole destination set and read every artifact before any body work.
    for (module in modules) require(Files.isRegularFile(module.input)) { "Input JAR does not exist: ${module.input}" }
    val keyPaths = modules.flatMap { listOfNotNull(it.config.integrityPrivateKey, it.config.integrityPublicKey) }
    val reportDestinations = modules.flatMap { m -> listOfNotNull(
      m.config.transformationReport?.let { "${m.stableId} report" to it },
      virtualizationReportPath(m)?.let { "${m.stableId} virtualization report" to it }) }
    AssemblyPaths.validate(
      modules.map { it.stableId to it.output } + reportDestinations + listOfNotNull(mappingOutput?.let { "mapping" to it }),
      modules.map { it.input } + externalClasspath + keyPaths)
    val contexts = modules.associate { it.stableId to JarReader().read(it.input) }
    val wholeView = WholeProgramView.of(contexts.values)
    contexts.values.forEach { it.wholeProgramView = wholeView }

    // Phase A: everything each artifact does before renaming, accumulating global keep rules.
    val keep = KeepRules()
    val prepared = modules.map { bodyPhase(it, contexts.getValue(it.stableId), keep) }
    val roots = prepared.flatMapTo(LinkedHashSet()) { it.roots }

    // Phase B: one rename over the union of every artifact's post-body classes.
    val union = ProgramUnion.build(modules.map { it.stableId to contexts.getValue(it.stableId) })
    val unionContext = union.context
    // Kotlin module files list a module's package facades by class name, so they must follow the global
    // rename. They are the one resource kind the union carries, under a per-artifact namespaced path so
    // equal paths from different artifacts cannot collide; the rewritten bytes are copied back below.
    val kotlinModules = modules.flatMap { module ->
      contexts.getValue(module.stableId).resources.filterKeys { it.endsWith(".kotlin_module") }.map { (path, entry) ->
        Triple(module.stableId, path, "${module.stableId}!/$path".also { unionContext.putResource(ResourceEntry(it, entry.data)) })
      }
    }
    unionContext.namePreservation = KeepNamePreservation(keep)
    val rootList = roots.toList()
    // Multi-Release safety, as in the single path but against the roots of the whole program: a versioned
    // class in one artifact may refer to a class another artifact renames.
    val stripMetadata = renameConfig.stripKotlinMetadata || renameConfig.kotlinMetadataMode == KotlinMetadataMode.STRIP
    for (artifact in prepared) {
      val module = artifact.module
      val note = try {
        MultiReleaseGuard.check(contexts.getValue(module.stableId).resources, rootList, stripMetadata)
      } catch (failure: IllegalArgumentException) {
        throw IllegalArgumentException("Artifact '${module.stableId}': ${failure.message}", failure)
      }
      val moduleContext = contexts.getValue(module.stableId)
      artifact.warnings += note + RunChecks.metadataAndSignatureWarnings(
        stripMetadata, moduleContext.classes.values.count(keep::kotlinClass), moduleContext.resources.keys)
    }
    unionContext.transformationInputs = object : TransformationInputs {
      override fun isApplicationClass(internalName: String) =
        rootList.any { (unionContext.originalClassNames[internalName] ?: internalName).startsWith("$it/") }
      override fun methodIdentity(owner: ClassNode, method: MethodNode) =
        unionContext.originalMethodIdentities[owner.name + "." + method.name + method.desc]
          ?: (owner.name + "." + method.name + method.desc)
    }
    // Rename-scope parity with the single path: unless the session strips Kotlin metadata, keep every
    // class outside the application roots (bundled libraries) from being renamed, so the assembly path
    // does not rename non-application classes a single `obfuscate` would leave untouched.
    val stripAllMetadata = renameConfig.stripKotlinMetadata || renameConfig.kotlinMetadataMode == KotlinMetadataMode.STRIP
    if (rootList.isNotEmpty() && !stripAllMetadata) {
      for (node in unionContext.classes.values) {
        val original = unionContext.originalClassNames[node.name] ?: node.name
        if (rootList.none { original.startsWith("$it/") }) keep.keepClass(node.name)
      }
    }
    val renamer = RenameTransformer(
      renameConfig.copy(classpath = externalClasspath, applicationPackages = rootList), keep)
    val renameReports = PipelineExecutor().execute(unionContext, listOf(renamer))
    // The whole-program rename's own diagnostics (not discarded): they concern every artifact, so
    // attach them to each artifact's warnings. Near-always empty for an assembly (no apply-mapping).
    val renameWarnings = renamer.warnings + renameReports.flatMap { it.warnings }

    for ((id, path, unionPath) in kotlinModules) {
      unionContext.resources[unionPath]?.let { contexts.getValue(id).putResource(ResourceEntry(path, it.data)) }
    }

    // Renamed application classes (original -> new) across the whole program, for the per-artifact
    // resource-reference diagnostic below (parity with the single-artifact path).
    val renamedApplicationClasses = renamer.classMapping
      .filter { (original, renamed) -> original != renamed && rootList.any { original.startsWith("$it/") } }

    // Phase C: give each artifact its renamed classes back and finish its pipeline under final names.
    val splitter = ArtifactSplitter(unionContext, union.origins, renamer.classMapping, renamer.packageMapping)
    val renamedView = WholeProgramView(unionContext.classes, wholeView.resources)
    for (artifact in prepared) {
      splitter.restore(artifact.module.stableId, artifact.context)
      artifact.context.wholeProgramView = renamedView
    }
    for (artifact in prepared) postRenamePhase(artifact, renamedApplicationClasses, renameWarnings)
    warnAboutSplitPackages(prepared)
    // Every artifact's final classes, so frames in one can merge types defined in another.
    val program = LinkedHashMap<String, ClassNode>()
    for (artifact in prepared) for ((name, node) in artifact.context.classes)
      if (name != ProgramUnion.MODULE_INFO) program.putIfAbsent(name, node)

    // Phase D: write one JAR per artifact.
    // All-or-nothing publication: every JAR is staged and verified first, then the destinations are
    // replaced together; any later failure (including afterWrite) restores the previous files.
    val transaction = OutputTransaction()
    var mappingText = ""
    try {
      for (artifact in prepared) {
        val config = artifact.module.config
        JarWriter().write(
          artifact.context,
          transaction.stage(artifact.module.output),
          renameConfig.reproducible,
          config.verifyOutput || config.protectionLevel == ProtectionLevel.STRONG,
          artifact.recomputeFrames,
          externalClasspath,
          // So a verification failure can name the extension passes that ran on this artifact, matching
          // the single-artifact path; the global rename pass is standard and excluded.
          artifact.reports.map { it.id }.filter { it !in StandardPassIds.all },
          program,
        )
        artifact.virtualizationReport?.let {
          Files.write(transaction.stage(virtualizationReportPath(artifact.module)!!), it.toByteArray())
        }
        // The artifact's own passes; the global rename is one whole-program pass and is not part of any
        // single artifact's report. Staged with the JARs so a failed run leaves no report behind.
        config.transformationReport?.let { TransformationReportWriter.writeContent(transaction.stage(it), artifact.reports) }
      }
      transaction.commit()
      // Match single-artifact write ordering: output processors see the finished JAR after it lands.
      for (artifact in prepared) artifact.processors.forEach { it.afterWrite(artifact.module.output) }

      // Provenance (gap closed): stamp the single cross-artifact mapping with one MappingSource per
      // output artifact (identifier = stableId, digest of the written JAR), mirroring the single-artifact
      // path's MappingSource(output, digest). One mapping covers N outputs, so a later apply-mapping run
      // can detect being pointed at a stale build of any one artifact. An empty mapping anchors nothing.
      // Computed after afterWrite (which may change a JAR), then published in the same transaction.
      val rawMapping = renamer.mappingText()
      mappingText = if (rawMapping.isEmpty()) rawMapping else MappingFormat.render(
        MappingFormat.parse(rawMapping).let { model ->
          model.copy(sources = model.sources + modules.map { MappingSource(it.stableId, MappingDigest.of(it.output)) })
        })
      mappingOutput?.let {
        Files.write(transaction.stage(it), mappingText.toByteArray())
        transaction.commit()
      }
    } catch (failure: Throwable) {
      transaction.rollback(failure)
      throw failure
    }

    transaction.finish()
    return AssemblyRun(modules.associate { it.stableId to it.output }, mappingText,
      prepared.associate { it.module.stableId to it.reports.toList() },
      prepared.associate { it.module.stableId to it.warnings.toList() })
  }

  /** Runs what one artifact's pipeline orders after renaming, on its restored context. */
  private fun postRenamePhase(
    artifact: Prepared, renamedApplicationClasses: Map<String, String>, renameWarnings: List<String>,
  ) {
    val context = artifact.context
    val reports = try {
      PipelineExecutor().execute(context, artifact.postRenamePasses, artifact.excludedClasses,
        artifact.excludedResources, detailed = true, baseline = artifact.baseline)
    } catch (failure: IllegalStateException) {
      throw IllegalStateException("Artifact '${artifact.module.stableId}': ${failure.message}", failure)
    }
    artifact.reports += reports
    artifact.warnings += reports.flatMap { it.warnings }
    // Warn when a renamed application class's original name survives in this artifact's retained
    // resources (config/descriptor/kotlin-reflect-by-name), then fold in the global rename warnings.
    artifact.warnings += ResourceReferenceScanner.scan(
      context.resources.filterKeys { it !in artifact.excludedResources }.mapValues { it.value.data },
      renamedApplicationClasses)
    artifact.warnings += renameWarnings
    AnnotationStripper.strip(context.classes.values, artifact.stripAnnotations)
    artifact.processors.forEach { it.beforeWrite(context) }
    artifact.cleanup()
  }

  /**
   * Generated helpers live in fixed packages, so two artifacts that are both named modules can end up
   * containing the same package, which the module system refuses to load from one layer.
   */
  private fun warnAboutSplitPackages(prepared: List<Prepared>) {
    val modular = prepared.filter { it.context.hasClass(ProgramUnion.MODULE_INFO) }
    val owners = modular.flatMap { artifact ->
      artifact.context.classes.keys.filter { '/' in it }.map { it.substringBeforeLast('/') }.distinct().map { it to artifact }
    }.groupBy({ it.first }, { it.second })
    for ((pkg, artifacts) in owners) if (artifacts.size > 1) for (artifact in artifacts) artifact.warnings +=
      "Package ${pkg.replace('/', '.')} exists in several named modules (${artifacts.joinToString { it.module.stableId }}); " +
        "they cannot be loaded together on the module path, only on the class path."
  }

  /**
   * The artifact's own generator. Artifacts that share a body seed (one convention applied to every
   * subproject) would otherwise draw identical names for the helper classes they generate, so a shared
   * seed is mixed with the artifact id; a seed only one artifact uses is taken as is.
   */
  private fun bodyRandom(module: AssemblyModule): Random {
    val seed = module.config.seed ?: return Random(SecureRandom().nextLong())
    return Random(if (modules.count { it.config.seed == seed } == 1) seed
      else seed * 31 + module.stableId.hashCode())
  }

  /** Runs one artifact's platform setup and the passes its pipeline orders before renaming. */
  private fun bodyPhase(module: AssemblyModule, context: ObfuscationContext, keep: KeepRules): Prepared {
    val config = module.config
    val options = MapPlatformOptions(config.platformOptions)
    val primary = Platforms.select(config.platform, context)
    val platform = CompositePlatform(listOf(primary) + config.additionalPlatforms.map { id ->
      require(id != "auto") { "Additional platforms must be selected explicitly" }
      Platforms.select(id, context)
    })
    val applied = PlatformExtensionApplier.apply(platform, context, options)
    val bundleStrip = AnnotationBundleExpander.expand(context.classes.values,
      AnnotationBundleExpander.classpathResolver(context.classes, externalClasspath))
    ObfuscationAnnotationPolicy.validate(context.classes.values)
    context.namePreservation = KeepNamePreservation(keep)
    config.keep.forEach(keep::add)
    platform.configure(context, options, keep)
    config.platformConfiguration?.invoke(keep)
    val entrypoints = platform.entrypoints(context, options).toMutableSet()
    context.resources["META-INF/MANIFEST.MF"]?.let { entry ->
      val manifest = Manifest(entry.data.inputStream())
      for (name in listOf("Main-Class", "Premain-Class", "Agent-Class", "Launcher-Agent-Class")) {
        manifest.mainAttributes.getValue(name)?.let {
          keep.keepClassNameAndPublicMembers(it)
          entrypoints += it.replace('.', '/')
        }
      }
    }
    val serviceRegistrations = mutableListOf<Pair<String, List<String>>>()
    for ((path, resource) in context.resources) if (path.startsWith("META-INF/services/")) {
      val iface = path.removePrefix("META-INF/services/")
      keep.keepClassNameAndPublicMembers(iface)
      val impls = resource.data.toString(Charsets.UTF_8).lineSequence().map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }.toList()
      impls.forEach(keep::keepClassNameAndPublicMembers)
      serviceRegistrations += path to (listOf(iface) + impls)
    }
    val roots = (entrypoints.mapNotNull { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) } +
      config.applicationPackages.map { it.replace('.', '/').trimEnd('/') }).filter(String::isNotEmpty).distinct()
    context.transformationInputs = object : TransformationInputs {
      override fun isApplicationClass(internalName: String) =
        roots.any { (context.originalClassNames[internalName] ?: internalName).startsWith("$it/") }
      override fun keepConstant(owner: String, field: String) = keep.field(owner, field)
      override fun methodIdentity(owner: ClassNode, method: MethodNode) =
        context.originalMethodIdentities[owner.name + "." + method.name + method.desc]
          ?: (owner.name + "." + method.name + method.desc)
    }
    context.transformationPolicy = FeaturePolicy(context.transformationPolicy, config.transformationBudget,
      config.protectionRules, context.transformationInputs::methodIdentity)
    for (owner in context.classes.values) for (method in owner.methods) context.transformationPolicy.budget(owner, method)

    val excludedClasses = linkedSetOf<String>()
    val excludedResources = linkedSetOf<String>()
    // Keep-rule parity with single-artifact `obfuscate`: @NoObfuscation classes/members, the regex
    // class/rename/resource exclusions must reach the shared keep set and this artifact's body
    // exclusions, or the assembly path would rename or transform what a single run preserves.
    val classExclusions = config.excludeClasses.map(::Regex)
    val renameExclusions = config.excludeRenaming.map(::Regex)
    val resourceExclusions = config.excludeResources.map(::Regex)
    for (owner in context.classes.values) {
      if (ObfuscationAnnotationPolicy.noObfuscation(owner) || classExclusions.any { it.matches(owner.name) })
        excludedClasses += owner.name
      owner.methods.filter(ObfuscationAnnotationPolicy::noObfuscation)
        .forEach { keep.keepMethod(owner.name, it.name, it.desc) }
      owner.fields.filter(ObfuscationAnnotationPolicy::noObfuscation)
        .forEach { keep.keepField(owner.name, it.name) }
    }
    excludedClasses.forEach(keep::keepClass)
    context.classes.keys.filter { name -> renameExclusions.any { it.matches(name) } }.forEach(keep::keepClass)
    context.resources.keys.filter { name -> resourceExclusions.any { it.matches(name) } }
      .forEach { excludedResources += it; keep.keepResource(it) }
    val processors = mutableListOf<OutputProcessor>()
    val random = bodyRandom(module)
    val keySources = RunKeySources.allocate(config, context, random)
    // Bodies still carry original names in this phase, so a sibling's input JAR resolves its types.
    val bodyClasspath = config.classpath + modules.filter { it !== module }.map { it.input }
    val assembly = object : AssemblyContext {
      override val input = module.input
      override val output = module.output
      override val reproducible = renameConfig.reproducible
      override fun protectInput(path: Path) {
        require(modules.none { ArtifactPaths.sameFile(path, it.output) }) {
          "Artifact '${module.stableId}': a package input must not be overwritten by any artifact output: $path"
        }
      }
      override fun excludeClass(internalName: String) { excludedClasses += internalName; keep.keepClass(internalName) }
      override fun excludeResource(path: String) { excludedResources += path; keep.keepResource(path) }
      override val context = context
      override val configuration = keep
      override val options = options
      override val applicationPackages = roots
      override val classpath = bodyClasspath
      override val random = random
      override val keySeed = keySources.keySeed
      override val keyChain = keySources.keyChain
      override val keyShards = keySources.keyShards
      override fun outputProcessor(processor: OutputProcessor) { processors += processor }
    }
    val registry = TransformerPipeline()
    // Honor per-artifact package selection, as single-artifact `obfuscate` does: opt out of the
    // standard recipe and/or add provider packages. Any renamer they register is dropped below, since
    // renaming is global. The standard package keeps the shared keep set (preparedKeep = keep).
    // Virtualization eligibility, analysed once here as `obfuscate` does so STRICT aborts, ELIGIBLE reports
    // each skipped method as a warning, and the standard package reuses the answer.
    val strong = config.protectionLevel == ProtectionLevel.STRONG
    val virtualizationAnalysis = VirtualizationAnalyzer(config.virtualizeMethods, config.excludeVirtualization,
      keep.virtualizationExclusions(), config.virtualizeFollowLambdas).analyze(context.classes.values.filter { node ->
      node.name !in excludedClasses && !(strong && roots.none { node.name.startsWith("$it/") }) })
    val virtualizationWarnings = try {
      virtualizationAnalysis.requireEligible(config.virtualizationSelectionMode).also {
        virtualizationAnalysis.requireVirtualized(config.requiredVirtualized)
      }
    } catch (failure: IllegalArgumentException) {
      throw IllegalArgumentException("Artifact '${module.stableId}': ${failure.message}", failure)
    }
    val virtualizationRequested = virtualizationAnalysis.selected > 0
    val packages = (if (module.noDefaultPackage) emptyList() else listOf(
      StandardPackage(config, keep, virtualizationRequested, constantStoreNamespaces[module.stableId]))) +
      TransformationPackages.select(module.packageIds, options) + module.customPackages
    try {
      packages.forEach { it.configure(assembly, registry) }
    } catch (failure: IllegalArgumentException) {
      // A configuration error (e.g. strong protection without an application root) names its artifact.
      throw IllegalArgumentException("Artifact '${module.stableId}': ${failure.message}", failure)
    }
    platform.extensions().filterIsInstance<PlatformPackages>()
      .flatMap { it.packages(context, options) }.forEach { it.configure(assembly, registry) }
    module.pipelineConfigurers.forEach { it.configure(registry) }
    // Full reflection scan (application roots + the experimental dynamic scan flag), matching the
    // single path; the warnings it returns are surfaced, not discarded.
    val moduleWarnings = ReflectionScanner.scan(context, keep, roots, config.experimentalReflectionScan).toMutableList()
    // Application-scoped service-registration diagnostic, as in the single path: a service file keeps
    // its provider classes by string, so warn which application classes renaming had to preserve.
    for ((path, names) in serviceRegistrations) {
      val pinned = names.map { it.replace('.', '/') }
        .filter { internal -> context.classes.containsKey(internal) && roots.any { internal.startsWith("$it/") } }
      if (pinned.isNotEmpty()) moduleWarnings +=
        "Service registration $path pins ${pinned.sorted()} (kept so ServiceLoader still resolves them); " +
          "exclude the resource to let them rename."
    }
    if (virtualizationRequested) moduleWarnings += virtualizationWarnings
    // The pipeline is cut at its renamer: that step is the whole-program rename, and what it orders
    // afterwards must wait for final names.
    if (registry[StandardPassIds.RENAME] == null) registry.add(GlobalRename)
    val ordered = registry.ordered()
    val cut = ordered.indexOfFirst { it.id == StandardPassIds.RENAME }
    val renamers = ordered.filter { it is RenamingTransformer || it.id == StandardPassIds.RENAME }
    renamers.filter { it !is RenameTransformer && it !== GlobalRename }.forEach {
      moduleWarnings += "Renaming pass '${it.id}' was not run: an assembly renames the whole program once, by its own settings"
    }
    val executor = PipelineExecutor()
    val baseline = executor.baseline(context)
    val bodyReports = executor.execute(context, ordered.take(cut) - renamers, excludedClasses, excludedResources,
      detailed = true, baseline = baseline)
    moduleWarnings += bodyReports.flatMap { it.warnings }
    if (bodyReports.none { it.id == StandardPassIds.VIRTUALIZATION && (it.metrics["transformed"] ?: 0L) > 0L }) {
      if (virtualizationRequested) moduleWarnings +=
        "No methods virtualized: selectors matched ${virtualizationAnalysis.selected} methods, but none were eligible"
      else if (config.virtualizeMethods.isNotEmpty()) moduleWarnings +=
        "No methods virtualized: selectors matched no non-excluded methods"
    }
    return Prepared(
      module, context, roots, excludedClasses, excludedResources, baseline,
      postRenamePasses = ordered.drop(cut) - renamers,
      processors = processors,
      // The eligibility analysis plus the methods whose encoded program overflowed at build time.
      virtualizationReport = virtualizationReportPath(module)?.let {
        val skips = ordered.filterIsInstance<VirtualizationTransformer>().singleOrNull()?.oversizeSkips.orEmpty()
        virtualizationAnalysis.copy(skipped = skips).toJson()
      },
      recomputeFrames = config.recomputeFrames || config.effectiveControlFlowMode != ControlFlowMode.NONE ||
        virtualizationRequested || ordered.any { it.requiresFrameRecomputation },
      warnings = moduleWarnings,
      reports = bodyReports.toMutableList(),
      // Session-wide annotation retention plus the artifact's own.
      stripAnnotations = AnnotationStripper.decider(
        renameConfig.keepObfuscationAnnotations || config.keepObfuscationAnnotations,
        renameConfig.keepAnnotations + config.keepAnnotations,
        renameConfig.stripAnnotations + config.stripAnnotations, bundleStrip = bundleStrip),
      cleanup = applied::cleanup,
    )
  }
}
