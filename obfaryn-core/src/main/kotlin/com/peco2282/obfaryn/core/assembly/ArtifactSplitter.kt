package com.peco2282.obfaryn.core.assembly

import com.peco2282.obfaryn.core.context.ObfuscationContext
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper
import org.objectweb.asm.tree.ClassNode

/**
 * Splits a renamed [ProgramUnion] back into its artifacts.
 *
 * After the whole-program rename, every class in [union] carries its new name while
 * [ObfuscationContext.originalClassNames] still maps it to its pre-rename name. Combined with
 * [ProgramUnion.origins], that decides which artifact each renamed class belongs to. Each artifact's
 * own resources stay local; only its `module-info` descriptor is rewritten here, applying the global
 * class and package mappings so its `exports`/`opens` follow classes that moved.
 *
 * @param union the renamed union context.
 * @param origins original internal class name to the artifact ids that defined it, from
 *   [ProgramUnion.origins]. A byte-identical duplicate maps to every artifact that shipped it, so it
 *   is written back into each of them.
 * @param classMapping the renamer's global original-to-new class mapping.
 * @param packageMapping the renamer's global original-to-new package mapping.
 */
class ArtifactSplitter(
  private val union: ObfuscationContext,
  private val origins: Map<String, Set<String>>,
  private val classMapping: Map<String, String>,
  private val packageMapping: Map<String, String>,
) {
  private val moduleRemapper = object : Remapper() {
    override fun map(internalName: String): String = classMapping[internalName] ?: internalName
    override fun mapPackageName(name: String): String = packageMapping[name] ?: name
  }

  /** The renamed classes belonging to [artifactId], keyed by their new internal name. */
  fun classesFor(artifactId: String): Map<String, ClassNode> =
    union.classes.filterKeys { newName ->
      origins[union.originalClassNames[newName] ?: newName]?.contains(artifactId) == true
    }

  /**
   * Replaces the pre-rename classes of [context] with [artifactId]'s renamed ones, so the artifact can
   * go on being transformed under its final names. The context keeps its identity (passes and output
   * processors configured against it stay valid) and its resources; its `module-info` is remapped, and
   * the original-name tables are carried over so rules still match original identities.
   */
  fun restore(artifactId: String, context: ObfuscationContext) {
    val moduleInfo = context.findClass(ProgramUnion.MODULE_INFO)?.let(::remapModule)
    context.classes.keys.toList().forEach(context::removeClass)
    moduleInfo?.let(context::putClass)
    classesFor(artifactId).values.forEach(context::putClass)
    context.originalClassNames.putAll(union.originalClassNames)
    context.originalMethodIdentities.putAll(union.originalMethodIdentities)
  }

  private fun remapModule(moduleInfo: ClassNode): ClassNode =
    ClassNode().also { moduleInfo.accept(ClassRemapper(it, moduleRemapper)) }
}
