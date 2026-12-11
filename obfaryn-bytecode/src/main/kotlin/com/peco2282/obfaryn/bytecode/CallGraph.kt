/*
 * Bytecode · method reachability.
 *
 * Standard-free call-graph reachability over a set of in-memory classes. `methodCallClosure` expands
 * a set of seed methods to everything they transitively call within a scope, following `invoke*`
 * instructions. No dependency on any other Obfaryn module: methods are identified by [MethodRef].
 */
package com.peco2282.obfaryn.bytecode

import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode

/**
 * Identity of a method by owner internal name, name and descriptor.
 *
 * @property owner the declaring class in JVM internal form (e.g. `com/example/Foo`).
 * @property name the method name (`<init>`/`<clinit>` for constructors and static initializers).
 * @property desc the JVM method descriptor (e.g. `(Ljava/lang/String;)V`).
 */
data class MethodRef(val owner: String, val name: String, val desc: String) {
  companion object {
    /** Normalizes a dotted owner name to internal form, matching how call sites are keyed. */
    fun of(owner: String, name: String, desc: String): MethodRef = MethodRef(owner.replace('.', '/'), name, desc)
  }
}

/**
 * [seeds] plus every method reachable from them by following `invoke*` instructions, restricted to
 * methods declared on a class accepted by [scope] (keyed by internal name → [ClassNode] in this map).
 *
 * Calls to constructors and static initializers (`<init>`/`<clinit>`) are **not** followed: such an
 * invocation is skipped, so those bodies are reached only when given directly as a [seed] (seeds are
 * not name-filtered). This keeps the closure to ordinary call behavior rather than pulling in object
 * initialization. A seed outside [scope] or missing from this map is dropped silently rather than
 * failing the walk.
 */
fun Map<String, ClassNode>.methodCallClosure(
  seeds: Set<MethodRef>,
  scope: (ClassNode) -> Boolean = { true },
): Set<MethodRef> {
  val methods: Map<MethodRef, MethodNode> = values.asSequence()
    .filter(scope)
    .flatMap { owner -> owner.methods.asSequence().map { MethodRef.of(owner.name, it.name, it.desc) to it } }
    .toMap()

  val visited = linkedSetOf<MethodRef>()
  val queue = ArrayDeque<MethodRef>()
  for (seed in seeds) if (seed in methods && visited.add(seed)) queue.addLast(seed)

  while (queue.isNotEmpty()) {
    val method = methods.getValue(queue.removeFirst())
    for (instruction in method.instructions) {
      val invoke = instruction as? MethodInsnNode ?: continue
      if (invoke.name.startsWith("<")) continue
      val target = MethodRef.of(invoke.owner, invoke.name, invoke.desc)
      if (target in methods && visited.add(target)) queue.addLast(target)
    }
  }
  return visited
}
