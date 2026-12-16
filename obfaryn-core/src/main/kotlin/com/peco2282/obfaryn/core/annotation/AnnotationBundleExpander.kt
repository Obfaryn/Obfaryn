package com.peco2282.obfaryn.core.annotation

import com.peco2282.obfaryn.api.annotation.ObfuscationAnnotationPolicy as Policy
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile

/**
 * Expands `@ObfuscationBundle`-marked composite annotations before policy resolution.
 *
 * A *bundle* is a user-defined `annotation class` carrying `ObfuscationAnnotationPolicy.OBFUSCATION_BUNDLE`
 * together with the policy annotations it stands for. For every class, method or field that uses a
 * bundle, this copies the bundle declaration's own policy annotations onto the using node (into its
 * runtime-invisible list, matching the annotations' `BINARY` retention). Downstream annotation-driven
 * selection then sees the composed set unchanged — both Obfaryn's built-in passes and host-loaded
 * extension recipes, including Pro, since the expander is agnostic about which concrete annotations it
 * carries.
 *
 * Rules:
 *  - **Opt-in**: only annotations whose declaration carries `@ObfuscationBundle` are expanded.
 *  - **Direct wins**: an annotation already written directly on the node is never overridden by a
 *    bundle-contributed one of the same type.
 *  - **Recursive**: a bundle may carry another bundle; expansion recurses with a visited-set and a
 *    depth cap ([MAX_DEPTH]).
 *  - **Structural meta excluded**: `@Target`/`@Retention`/`@Documented`/`kotlin.Metadata` and the
 *    bundle marker itself are not carried.
 *  - **Unresolved is opaque**: an annotation whose declaration is not found (not in the input and not
 *    on the classpath) is left unexpanded; ordinary non-bundle annotations resolve to non-bundles and
 *    are ignored. Resolution results, positive and negative, are cached.
 *
 * Run this before `ObfuscationAnnotationPolicy.validate` so validation and all later resolution act on
 * the expanded set.
 */
object AnnotationBundleExpander {
  const val MAX_DEPTH = 16

  private val STRUCTURAL_META_PREFIXES = listOf("Ljava/lang/annotation/", "Lkotlin/annotation/")
  private val STRUCTURAL_META_EXACT = setOf("Lkotlin/Metadata;", Policy.OBFUSCATION_BUNDLE)

  /**
   * Mutates the annotation lists of [classes] in place, expanding every bundle usage.
   *
   * @param resolve maps an annotation's internal class name (e.g. `com/example/SecureHot`) to its
   *   declaring [ClassNode], or `null` when it cannot be found. Build one with [classpathResolver].
   * @throws IllegalArgumentException if a single bundle's contributed set is self-conflicting.
   */
  fun expand(classes: Collection<ClassNode>, resolve: (String) -> ClassNode?) {
    val bundleCache = HashMap<String, List<AnnotationNode>?>()
    for (owner in classes) {
      expandNode(owner.name, { owner.visibleAnnotations }, { owner.invisibleAnnotations },
        { owner.invisibleAnnotations = it }, resolve, bundleCache)
      for (method in owner.methods) expandNode(owner.name + "." + method.name + method.desc,
        { method.visibleAnnotations }, { method.invisibleAnnotations },
        { method.invisibleAnnotations = it }, resolve, bundleCache)
      for (field in owner.fields) expandNode(owner.name + "." + field.name + ":" + field.desc,
        { field.visibleAnnotations }, { field.invisibleAnnotations },
        { field.invisibleAnnotations = it }, resolve, bundleCache)
    }
  }

  private fun expandNode(
    target: String,
    visible: () -> List<AnnotationNode>?,
    invisible: () -> List<AnnotationNode>?,
    setInvisible: (MutableList<AnnotationNode>) -> Unit,
    resolve: (String) -> ClassNode?,
    bundleCache: MutableMap<String, List<AnnotationNode>?>,
  ) {
    val present = (visible().orEmpty() + invisible().orEmpty()).map { it.desc }
    if (present.isEmpty()) return
    val direct = present.toHashSet()
    // Preserve encounter order so output is deterministic (reproducible builds).
    val contributed = LinkedHashMap<String, AnnotationNode>()
    for (desc in present) collect(target, desc, direct, contributed, resolve, bundleCache, HashSet(), 0)
    if (contributed.isEmpty()) return
    val additions = contributed.values.filter { it.desc !in direct }
    if (additions.isEmpty()) return
    val list = invisible()?.toMutableList() ?: mutableListOf()
    additions.forEach { list.add(copy(it)) }
    setInvisible(list)
  }

  /** Collects the policy annotations a bundle contributes, recursing into nested bundles. */
  private fun collect(
    target: String,
    descriptor: String,
    direct: Set<String>,
    out: MutableMap<String, AnnotationNode>,
    resolve: (String) -> ClassNode?,
    bundleCache: MutableMap<String, List<AnnotationNode>?>,
    visited: MutableSet<String>,
    depth: Int,
  ) {
    if (depth >= MAX_DEPTH || !visited.add(descriptor)) return
    val meta = bundleContents(descriptor, resolve, bundleCache) ?: return
    val contributedHere = linkedSetOf<String>()
    for (annotation in meta) {
      contributedHere += annotation.desc
      // Direct annotations win; a nearer bundle wins over a nested one (first put stays).
      if (annotation.desc !in direct) out.putIfAbsent(annotation.desc, annotation)
      collect(target, annotation.desc, direct, out, resolve, bundleCache, visited, depth + 1)
    }
    checkSelfConflict(target, descriptor, contributedHere)
  }

  /**
   * Returns the carried annotations of a bundle declaration, or `null` when [descriptor] is not a
   * resolvable bundle. Cached by descriptor.
   */
  private fun bundleContents(
    descriptor: String,
    resolve: (String) -> ClassNode?,
    cache: MutableMap<String, List<AnnotationNode>?>,
  ): List<AnnotationNode>? = cache.getOrPut(descriptor) {
    val internalName = internalName(descriptor) ?: return@getOrPut null
    val declaration = resolve(internalName) ?: return@getOrPut null
    val own = (declaration.visibleAnnotations.orEmpty() + declaration.invisibleAnnotations.orEmpty())
    if (own.none { it.desc == Policy.OBFUSCATION_BUNDLE }) return@getOrPut null
    own.filterNot { it.desc in STRUCTURAL_META_EXACT || STRUCTURAL_META_PREFIXES.any(it.desc::startsWith) }
  }

  private fun checkSelfConflict(target: String, bundle: String, descriptors: Set<String>) {
    val policy = Policy
    val name = internalName(bundle)?.substringAfterLast('/') ?: bundle
    require(!(policy.NO_OBFUSCATION in descriptors && policy.RENAME_ONLY in descriptors)) {
      "Bundle @$name used on $target declares conflicting @NoObfuscation and @RenameOnly"
    }
    require(!(policy.VIRTUALIZE in descriptors && descriptors.any {
      it == policy.HOT_PATH || it == policy.RENAME_ONLY || it == policy.NO_OBFUSCATION || it == policy.NO_VIRTUALIZE
    })) {
      "Bundle @$name used on $target declares @Virtualize combined with " +
        "@HotPath, @RenameOnly, @NoObfuscation, or @NoVirtualize"
    }
  }

  private fun internalName(descriptor: String): String? =
    if (descriptor.length > 2 && descriptor[0] == 'L' && descriptor.last() == ';')
      descriptor.substring(1, descriptor.length - 1) else null

  private fun copy(node: AnnotationNode) = AnnotationNode(node.desc).also { it.values = node.values?.toMutableList() }

  /**
   * Resolves an annotation declaration by internal name: first from the already-loaded [classes],
   * then by reading `<name>.class` from each classpath entry (JAR or directory). Only class metadata
   * is parsed. Caches hits and misses.
   */
  fun classpathResolver(classes: Map<String, ClassNode>, classpath: List<Path>): (String) -> ClassNode? {
    val cache = HashMap<String, ClassNode?>()
    return { internalName ->
      cache.getOrPut(internalName) {
        classes[internalName] ?: readFromClasspath(internalName, classpath)
      }
    }
  }

  private fun readFromClasspath(internalName: String, classpath: List<Path>): ClassNode? {
    val entry = "$internalName.class"
    for (path in classpath) {
      val bytes = try {
        when {
          Files.isDirectory(path) -> path.resolve(entry).takeIf(Files::isRegularFile)?.let(Files::readAllBytes)
          Files.isRegularFile(path) -> JarFile(path.toFile()).use { jar ->
            jar.getJarEntry(entry)?.let { e -> jar.getInputStream(e).use { it.readBytes() } }
          }
          else -> null
        }
      } catch (_: Exception) {
        null
      } ?: continue
      return try {
        ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
      } catch (_: Exception) {
        null
      }
    }
    return null
  }
}
