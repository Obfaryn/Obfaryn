package com.peco2282.obfaryn.core.transformer

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.bytecode.ClassHierarchy
import com.peco2282.obfaryn.core.platformClassLoader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.commons.SerialVersionUIDAdder
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldNode
import java.nio.file.Path

/**
 * Declares the original default `serialVersionUID` on serializable classes that keep their name.
 *
 * Without a declared one, the JVM hashes the class's members, so renamed or injected members change the
 * value and streams written by the original class no longer deserialize. The values are computed from
 * [original] on construction, before any pass runs. Which names survive is only known after the rename,
 * hence the late position; a renamed class cannot be read from such a stream anyway and is left alone.
 * Classes whose supertypes cannot be resolved are skipped.
 */
class SerialVersionTransformer(original: Map<String, ClassNode>, classpath: List<Path>) : Transformer {
  override val id = StandardPassIds.SERIAL_VERSION
  override val order = 41
  override val after = setOf(StandardPassIds.RENAME)
  var count = 0
    private set
  override val transformedCount: Int get() = count

  private val versions: Map<String, Long> = ClassHierarchy(original, classpath, platformClassLoader()).use { hierarchy ->
    original.values.filter { node ->
      node.access and (Opcodes.ACC_INTERFACE or Opcodes.ACC_ENUM or Opcodes.ACC_MODULE) == 0 &&
        node.superName != "java/lang/Record" && node.fields.none { it.name == FIELD } && serializable(hierarchy, node)
    }.associate { it.name to defaultVersion(it) }
  }

  override fun transform(context: ObfuscationContext) {
    count = 0
    // The renamer never reuses an original name, so an entry under that name is the same class.
    for ((name, version) in versions) {
      val node = context.findClass(name) ?: continue
      if (!context.transformationPolicy.canTransformMetadata(node) || node.fields.any { it.name == FIELD }) continue
      node.fields.add(FieldNode(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL, FIELD, "J", null, version))
      count++
    }
  }

  private fun serializable(hierarchy: ClassHierarchy, node: ClassNode): Boolean {
    val pending = ArrayDeque(listOfNotNull(node.superName) + node.interfaces)
    val seen = HashSet<String>()
    while (pending.isNotEmpty()) {
      val name = pending.removeFirst()
      if (name == "java/io/Serializable" || name == "java/io/Externalizable") return true
      if (!seen.add(name)) continue
      val info = hierarchy.lookup(name) ?: continue
      info.superName?.let(pending::add)
      pending += info.interfaces
    }
    return false
  }

  private fun defaultVersion(node: ClassNode): Long {
    var version = 0L
    node.accept(object : SerialVersionUIDAdder(Opcodes.ASM9, null) {
      override fun addSVUID(svuid: Long) { version = svuid }
    })
    return version
  }

  private companion object { const val FIELD = "serialVersionUID" }
}
