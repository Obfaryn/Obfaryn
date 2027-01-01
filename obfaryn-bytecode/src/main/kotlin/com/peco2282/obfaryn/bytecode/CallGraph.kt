/*
 * Bytecode · method reachability.
 *
 * Standard-free call-graph reachability over a set of in-memory classes. `methodCallClosure` expands
 * a set of seed methods to everything they transitively call within a scope, following `invoke*`
 * instructions. No dependency on any other Obfaryn module: methods are identified by [MethodRef].
 */
package com.peco2282.obfaryn.bytecode

import org.objectweb.asm.Handle
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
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
 *
 * A call target is resolved to the class that actually *declares* `(name, desc)`: `javac` records
 * the static receiver type as the instruction owner, so `invokevirtual Sub.helper()` where `helper`
 * is declared in `Base` is followed by walking `Sub`'s superclass and interface chain (through this
 * map) to `Base`. The walk does not expand to overriding methods in subtypes. `invokedynamic` sites
 * are followed through the `Handle`s in their bootstrap arguments (and bootstrap handle), so a
 * callback written as a lambda or method reference reaches its synthetic/target body.
 */
fun Map<String, ClassNode>.methodCallClosure(
  seeds: Set<MethodRef>,
  scope: (ClassNode) -> Boolean = { true },
): Set<MethodRef> {
  val methods: Map<MethodRef, MethodNode> = values.asSequence()
    .filter(scope)
    .flatMap { owner -> owner.methods.asSequence().map { MethodRef.of(owner.name, it.name, it.desc) to it } }
    .toMap()

  // Resolve (owner, name, desc) to the in-scope declared method, walking the superclass then
  // interface chain since the instruction owner is only the static receiver type. Returns null when
  // no declaring class in this map (and in scope) provides it.
  fun resolve(owner: String, name: String, desc: String): MethodRef? {
    val seen = HashSet<String>()
    // Phase 1: the superclass chain. A method declared in a superclass takes precedence over an
    // interface default (JVM resolution, JEP §5.4.3.3), so the whole class chain is searched before
    // any interface. Interfaces met along the way are collected for phase 2.
    val interfaceRoots = ArrayDeque<String>()
    var current: String? = owner.replace('.', '/')
    while (current != null && seen.add(current)) {
      val ref = MethodRef(current, name, desc)
      if (ref in methods) return ref
      val node = this[current]
      node?.interfaces?.forEach(interfaceRoots::addLast)
      current = node?.superName
    }
    // Phase 2: the superinterface chain, breadth-first.
    while (interfaceRoots.isNotEmpty()) {
      val iface = interfaceRoots.removeFirst()
      if (!seen.add(iface)) continue
      val ref = MethodRef(iface, name, desc)
      if (ref in methods) return ref
      this[iface]?.interfaces?.forEach(interfaceRoots::addLast)
    }
    return null
  }

  val visited = linkedSetOf<MethodRef>()
  val queue = ArrayDeque<MethodRef>()
  for (seed in seeds) if (seed in methods && visited.add(seed)) queue.addLast(seed)

  fun enqueue(target: MethodRef?) {
    if (target != null && visited.add(target)) queue.addLast(target)
  }

  while (queue.isNotEmpty()) {
    val method = methods.getValue(queue.removeFirst())
    for (instruction in method.instructions) {
      when (instruction) {
        is MethodInsnNode -> {
          if (instruction.name.startsWith("<")) continue
          enqueue(resolve(instruction.owner, instruction.name, instruction.desc))
        }
        is InvokeDynamicInsnNode -> {
          // Lambda/method-reference bodies are reached only through the Handles the bootstrap
          // carries, never through a plain invoke of the synthetic method.
          val handles = sequence {
            yield(instruction.bsm)
            for (arg in instruction.bsmArgs) if (arg is Handle) yield(arg)
          }
          for (handle in handles) {
            if (handle.name.startsWith("<")) continue
            enqueue(resolve(handle.owner, handle.name, handle.desc))
          }
        }
      }
    }
  }
  return visited
}
