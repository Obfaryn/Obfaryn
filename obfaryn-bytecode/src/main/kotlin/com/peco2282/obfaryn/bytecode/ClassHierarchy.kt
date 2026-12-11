/*
 * Bytecode · class hierarchy resolution.
 *
 * Standard-free resolution of the supertype/interface/method-access graph across a set of in-memory
 * classes plus a classpath of dependency archives/directories and JDK class resources. The common
 * use is computing a [commonSuperClass] for ASM's `ClassWriter` frame recomputation without loading
 * the classes, but [lookup] exposes the raw per-class [Info] for other analyses (e.g. override
 * families). No dependency on any other Obfaryn module.
 */
package com.peco2282.obfaryn.bytecode

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile

/**
 * Resolves hierarchy from the given in-memory [classes] (internal name → node), the [classpath]
 * (dependency archives and directories) and, last, [resourceLoader]'s class resources (for JDK and
 * other runtime types). [classes] always win over the classpath, which always wins over the loader.
 *
 * Resolution order for a name not in [classes]: each classpath directory (as `name.class`), then
 * each classpath archive entry, then [resourceLoader]. Results are cached, including negative
 * lookups (an unresolvable name is remembered as such). The relationship between the in-memory
 * nodes and this resolver is read-only: querying never mutates the supplied [ClassNode]s.
 *
 * Two resolution styles:
 * - [lookup] is total: it returns `null` for a name it cannot resolve, so callers that tolerate
 *   missing dependencies (e.g. a best-effort override-family scan) can proceed. This matches the
 *   under-reporting policy of the map-only [isSubtypeOf].
 * - [isAssignable] and [commonSuperClass] are strict: if a class on the path between the queried
 *   types cannot be resolved they throw [IllegalStateException], because a frame-recomputation
 *   caller must not silently compute a wrong common supertype. Add the missing class to [classpath].
 *
 * Arrays are handled per the JVM: an array type's supertypes are `Object`, `Cloneable` and
 * `Serializable`, and two array types relate by covariance of their element types. Interfaces have
 * no meaningful single superclass, so [commonSuperClass] of (or with) an interface is `Object`.
 *
 * The [classes] passed in are read into an immutable snapshot at construction: later edits to those
 * [ClassNode]s' `superName`, `interfaces`, `access` or method tables are not reflected by this
 * instance. Build a new [ClassHierarchy] after mutating the hierarchy you need resolved.
 *
 * Holds open archive handles; [close] releases them. Use it as an [AutoCloseable]
 * (`ClassHierarchy(...).use { ... }`). If the constructor throws (e.g. a missing or unreadable
 * classpath entry), any archives already opened are closed before the exception propagates.
 */
open class ClassHierarchy(
  classes: Map<String, ClassNode>,
  classpath: List<Path>,
  private val resourceLoader: ClassLoader = ClassLoader.getSystemClassLoader(),
) : AutoCloseable {
  /**
   * The resolved facts about one class needed for hierarchy queries.
   *
   * @property superName the superclass internal name, or `null` for `java/lang/Object`.
   * @property interfaces the directly-implemented interface internal names.
   * @property access the class access flags (an `ACC_*` bitset).
   * @property methods each declared method's `(name, descriptor)` to its access flags.
   */
  data class Info(
    val superName: String?, val interfaces: List<String>, val access: Int,
    val methods: Map<Pair<String, String>, Int>,
  ) {
    /** Whether this class is an interface (`ACC_INTERFACE`). */
    val isInterface: Boolean get() = access and Opcodes.ACC_INTERFACE != 0
  }

  private val input = classes.mapValues { (_, node) ->
    Info(node.superName, node.interfaces.toList(), node.access,
      node.methods.associate { (it.name to it.desc) to it.access })
  }
  private val archives = mutableListOf<JarFile>()
  private val directories = mutableListOf<Path>()
  private val cache = mutableMapOf<String, Info?>()

  init {
    try {
      for (path in classpath) {
        require(Files.exists(path)) { "Classpath entry does not exist: $path" }
        if (Files.isDirectory(path)) directories.add(path)
        else archives.add(JarFile(path.toFile()))
      }
    } catch (t: Throwable) {
      // A later entry failing (missing, or not a readable jar) must not leak the archives already
      // opened for earlier entries, since a throwing constructor leaves no instance for close().
      archives.forEach { runCatching { it.close() } }
      throw t
    }
  }

  /**
   * The resolved [Info] for [name] (JVM internal form, e.g. `java/util/List`), or `null` if it is
   * in neither [classes], the classpath, nor the resource loader. Never throws for a missing class;
   * the result is cached (including the `null`).
   */
  fun lookup(name: String): Info? {
    input[name]?.let { return it }
    if (name in cache) return cache[name]
    val bytes = sequence {
      for (directory in directories) {
        val file = directory.resolve("$name.class")
        if (Files.isRegularFile(file)) yield(Files.readAllBytes(file))
      }
      for (archive in archives) {
        val entry = archive.getJarEntry("$name.class") ?: continue
        yield(archive.getInputStream(entry).use { it.readBytes() })
      }
      resourceLoader.getResourceAsStream("$name.class").use { yield(it?.readBytes()) }
    }.firstOrNull() ?: run { cache[name] = null; return null }
    val reader = ClassReader(bytes)
    val node = ClassNode()
    reader.accept(node, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    val result = Info(node.superName, node.interfaces.toList(), node.access,
      node.methods.associate { (it.name to it.desc) to it.access })
    cache[name] = result
    return result
  }

  private fun info(name: String): Info = lookup(name)
    ?: throw IllegalStateException("Cannot resolve class hierarchy for $name; add its dependency with --classpath")

  private fun parents(name: String): List<String> {
    if (name.startsWith("[")) return listOf("java/lang/Object", "java/lang/Cloneable", "java/io/Serializable")
    val current = info(name)
    return listOfNotNull(current.superName) + current.interfaces
  }

  private fun assignable(target: String, source: String, seen: MutableSet<String> = mutableSetOf()): Boolean {
    if (target == source || target == "java/lang/Object") return true
    if (!seen.add(source)) return false
    if (source.startsWith("[")) {
      if (target in setOf("java/lang/Cloneable", "java/io/Serializable")) return true
      if (!target.startsWith("[")) return false
      val targetComponent = target.drop(1)
      val sourceComponent = source.drop(1)
      if (!targetComponent.startsWith("L") && !targetComponent.startsWith("[")) return false
      if (!sourceComponent.startsWith("L") && !sourceComponent.startsWith("[")) return false
      return assignable(targetComponent.removeSurrounding("L", ";"), sourceComponent.removeSurrounding("L", ";"))
    }
    if (target.startsWith("[")) return false
    return parents(source).any { assignable(target, it, seen) }
  }

  /**
   * Whether a value of [subtype] is assignable to a reference of [superType] — that is, [superType]
   * is [subtype], a superclass of it, or an interface it implements (arrays per the JVM rules in the
   * class KDoc). Names may be dotted or JVM internal form.
   *
   * Strict: throws [IllegalStateException] if a class between the two cannot be resolved from
   * [classes], the classpath or the resource loader. Use [lookup] for a missing-tolerant query.
   */
  fun isAssignable(superType: String, subtype: String): Boolean =
    assignable(superType.toInternalName(), subtype.toInternalName())

  /**
   * The nearest common superclass of internal names [a] and [b], as ASM's `ClassWriter` needs for
   * frame recomputation. If one is assignable to the other (including via an interface) that type is
   * returned; otherwise the search walks superclasses and falls back to `java/lang/Object` — in
   * particular, two otherwise-unrelated types resolve to `Object` once an array or interface is
   * involved. Strict: throws [IllegalStateException] on an unresolvable class (see [isAssignable]).
   */
  fun commonSuperClass(a: String, b: String): String {
    if (assignable(a, b)) return a
    if (assignable(b, a)) return b
    if (a.startsWith("[") || b.startsWith("[") || info(a).isInterface || info(b).isInterface) return "java/lang/Object"
    var cursor: String? = a
    while (cursor != null) {
      if (assignable(cursor, b)) return cursor
      cursor = info(cursor).superName
    }
    return "java/lang/Object"
  }

  override fun close() { archives.forEach(JarFile::close) }
}
