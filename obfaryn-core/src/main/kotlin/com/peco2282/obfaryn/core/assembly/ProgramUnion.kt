package com.peco2282.obfaryn.core.assembly

import com.peco2282.obfaryn.core.context.ObfuscationContext
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.tree.ClassNode

/**
 * The single naming universe a cross-artifact rename operates on, plus the ledger that routes each
 * renamed class back to the artifact it came from.
 *
 * [context] presents every artifact's classes as one [ObfuscationContext] sharing the original
 * [ClassNode] instances (never copies), so the renamer sees one program and rewrites references
 * across artifact boundaries. It carries no resources: resource paths collide between artifacts and
 * are kept local to each one. [origins] maps every original internal class name to the ids of the
 * artifacts that defined it, and is the sole basis for splitting the renamed result back out. A name
 * maps to more than one id only when several artifacts shipped a byte-identical copy of it (a shaded
 * or bundled duplicate); the split then emits the renamed class back into every one of them.
 *
 * `module-info` is excluded from the union: every artifact's module descriptor shares the internal
 * name `module-info`, so it cannot live in one naming universe. It stays with each artifact and is
 * remapped locally when the result is written.
 */
class ProgramUnion private constructor(
  val context: ObfuscationContext,
  val origins: Map<String, Set<String>>,
) {
  companion object {
    const val MODULE_INFO = "module-info"

    /**
     * Builds the union of [modules] (artifact id to that artifact's post-body context).
     *
     * A class name defined by more than one artifact is accepted only when the definitions are
     * byte-identical — the shaded/bundled-duplicate case, where several artifacts each ship the same
     * compiled class. Such a duplicate enters the naming universe once (so the renamer gives it one
     * consistent new name across every artifact that references it) and is recorded against all the
     * artifacts that defined it, so the split writes the renamed class back into each of them.
     *
     * @throws IllegalArgumentException if two artifacts define a class with the same internal name but
     *   *different* content — a genuine conflict (for example a body pass transformed one copy, or two
     *   generated helpers collide). Give the colliding artifacts disjoint helper namespaces, or keep
     *   the conflicting class out of one of them, to avoid it.
     */
    fun build(modules: List<Pair<String, ObfuscationContext>>): ProgramUnion {
      val classes = LinkedHashMap<String, ClassNode>()
      val origins = LinkedHashMap<String, MutableSet<String>>()
      for ((id, module) in modules) {
        for ((name, node) in module.classes) {
          if (name == MODULE_INFO) continue
          val owners = origins[name]
          if (owners == null) {
            origins[name] = linkedSetOf(id)
            classes[name] = node
          } else {
            // Same internal name from another artifact: allowed only as a byte-identical duplicate.
            require(identical(classes.getValue(name), node)) {
              "Class $name is defined by both artifact '${owners.first()}' and artifact '$id' with " +
                "different content; cross-artifact assembly requires a single naming universe in which a " +
                "shared class name carries identical bytes (a shaded/bundled duplicate). Give the " +
                "artifacts disjoint helper namespaces, or keep the class out of one of them."
            }
            owners.add(id)
          }
        }
      }
      val union = ObfuscationContext(classes, LinkedHashMap())
      // Carry over any original-name tracking the artifacts' body passes recorded, so the renamer's
      // identity resolution and the post-rename split both see pre-assembly identities.
      for ((_, module) in modules) {
        for ((mapped, original) in module.originalClassNames) if (mapped != MODULE_INFO) union.originalClassNames[mapped] = original
        union.originalMethodIdentities.putAll(module.originalMethodIdentities)
      }
      return ProgramUnion(union, origins)
    }

    /**
     * Whether two class nodes are the same class for assembly purposes: equal once serialized without
     * debug information (line numbers and local-variable tables differ harmlessly between otherwise
     * identical copies). Two shaded copies of one compiled class pass; a class one artifact's body pass
     * has transformed does not.
     */
    private fun identical(a: ClassNode, b: ClassNode): Boolean =
      serialized(a).contentEquals(serialized(b))

    private fun serialized(node: ClassNode): ByteArray {
      val raw = ClassWriter(0).also(node::accept).toByteArray()
      val stripped = ClassNode()
      ClassReader(raw).accept(stripped, ClassReader.SKIP_DEBUG)
      return ClassWriter(0).also(stripped::accept).toByteArray()
    }
  }
}
