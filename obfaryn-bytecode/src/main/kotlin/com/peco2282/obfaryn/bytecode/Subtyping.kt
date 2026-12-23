/*
 * obfaryn-bytecode · supertype tests.
 *
 * `isSubtypeOf` walks a class map to tell whether a type is or extends/implements another. Types
 * absent from the map end that branch of the walk, so results may under-report across whatever
 * boundary the map represents. This is the standard-free, framework-free core; the context-aware
 * overloads that resolve a run's `classes` map live in `obfaryn-api` (`api.platform`).
 *
 * Relationship to [ClassHierarchy]: both answer subtype questions, but with deliberately different
 * missing-type policies. [isSubtypeOf] consults only the given map (no classpath, no JDK) and treats
 * an absent class as the end of that branch (returns `false` rather than failing) — a cheap,
 * best-effort test over a known set of nodes. [ClassHierarchy.isAssignable] additionally resolves
 * through the classpath and JDK and throws when a class between the two cannot be resolved — the
 * authoritative test a frame-recomputation caller needs. Pick the map-only form when under-reporting
 * across the map boundary is acceptable, and the resolver when it is not.
 */
package com.peco2282.obfaryn.bytecode

import org.objectweb.asm.tree.ClassNode

/**
 * True if [name] is or extends/implements [supertypeName], walking superclasses and interfaces
 * through this map. Both names may use dotted or JVM internal form. A class absent from this
 * map (a dependency not present in the map) ends that branch of the walk rather than failing it,
 * so a hierarchy that crosses outside the map's scope may under-report.
 */
fun Map<String, ClassNode>.isSubtypeOf(name: String, supertypeName: String): Boolean {
  val target = supertypeName.toInternalName()
  val visited = hashSetOf<String>()
  fun walk(internalName: String): Boolean {
    if (internalName == target) return true
    if (!visited.add(internalName)) return false
    val node = this[internalName] ?: return false
    return node.superName != null && walk(node.superName) || node.interfaces.orEmpty().any(::walk)
  }
  return walk(name.toInternalName())
}

/**
 * True if [name] is or extends/implements [supertype], computed from the real class instead of a
 * hand-written name. Only usable when [supertype] is actually on the current classpath; a target
 * framework's type that is deliberately not depended on still needs the string-based [isSubtypeOf]
 * overload above.
 */
fun Map<String, ClassNode>.isSubtypeOf(name: String, supertype: Class<*>): Boolean = isSubtypeOf(name, supertype.name)

/** `classes.isSubtypeOf<Runnable>(name)`; see the [Class]-based overload above. */
inline fun <reified T> Map<String, ClassNode>.isSubtypeOf(name: String): Boolean = isSubtypeOf(name, T::class.java)
