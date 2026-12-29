package com.peco2282.obfaryn.core.rename

import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode

/**
 * The names each class must not give to its own renamed members because a reference already resolves
 * *through* that class to an inherited one.
 *
 * A compiler names the static receiver type as the owner of a member reference, so `Sub.a` may mean a
 * field declared by a superclass. JVM resolution starts at `Sub`: were one of its own fields renamed to
 * `a` with the same descriptor, the reference would silently bind to it instead. Reserved are the
 * members of ancestors inside the archive (an outside consumer may use them) and, for ancestors that are
 * not, whatever the archive's own code refers to; no library hierarchy has to be resolvable.
 *
 * Inherited members that are themselves renamed are covered by their new names in [RenameTransformer];
 * the ones collected here keep theirs.
 */
internal class InheritedMembers(nodes: List<ClassNode>) {
  private val classes = nodes.associateBy { it.name }
  private val fields = hashMapOf<String, MutableSet<String>>()
  private val methods = hashMapOf<String, MutableSet<Pair<String, String>>>()

  init {
    for (node in nodes) for (ancestor in ancestors(node)) {
      ancestor.fields.filter { it.access and Opcodes.ACC_PRIVATE == 0 }.forEach { reserveField(node.name, it.name) }
      ancestor.methods.filter { it.access and Opcodes.ACC_PRIVATE == 0 && !it.name.startsWith('<') }
        .forEach { reserveMethod(node.name, it.name, it.desc) }
    }
    for (node in nodes) for (method in node.methods) for (insn in method.instructions) visit(insn)
  }

  fun fieldNames(owner: String): Set<String> = fields[owner].orEmpty()
  fun methodSignatures(owner: String): Set<Pair<String, String>> = methods[owner].orEmpty()

  private fun visit(insn: AbstractInsnNode) {
    when (insn) {
      is FieldInsnNode -> fieldReference(insn.owner, insn.name, insn.desc)
      is MethodInsnNode -> methodReference(insn.owner, insn.name, insn.desc)
      is InvokeDynamicInsnNode -> { constant(insn.bsm); insn.bsmArgs.forEach(::constant) }
      is LdcInsnNode -> constant(insn.cst)
    }
  }

  private fun constant(value: Any?) {
    when (value) {
      is Handle -> if (value.tag <= Opcodes.H_PUTSTATIC) fieldReference(value.owner, value.name, value.desc)
        else methodReference(value.owner, value.name, value.desc)
      is ConstantDynamic -> {
        constant(value.bootstrapMethod)
        for (index in 0 until value.bootstrapMethodArgumentCount) constant(value.getBootstrapMethodArgument(index))
      }
    }
  }

  private fun fieldReference(owner: String, name: String, desc: String) =
    passThrough(owner) { node -> node.fields.any { it.name == name && it.desc == desc } }
      .forEach { reserveField(it, name) }

  private fun methodReference(owner: String, name: String, desc: String) {
    if (name.startsWith('<')) return
    passThrough(owner) { node -> node.methods.any { it.name == name && it.desc == desc } }
      .forEach { reserveMethod(it, name, desc) }
  }

  /** The archive classes JVM resolution searches, starting at [owner], before one that [declares] the member. */
  private fun passThrough(owner: String, declares: (ClassNode) -> Boolean): Set<String> {
    val passed = linkedSetOf<String>()
    fun visit(name: String) {
      val node = classes[name] ?: return
      if (declares(node) || !passed.add(name)) return
      node.superName?.let(::visit)
      node.interfaces.forEach(::visit)
    }
    visit(owner)
    return passed
  }

  private fun ancestors(node: ClassNode): Set<ClassNode> {
    val result = linkedSetOf<ClassNode>()
    fun visit(name: String) {
      val parent = classes[name] ?: return
      if (!result.add(parent)) return
      parent.superName?.let(::visit)
      parent.interfaces.forEach(::visit)
    }
    node.superName?.let(::visit)
    node.interfaces.forEach(::visit)
    return result
  }

  private fun reserveField(owner: String, name: String) { fields.getOrPut(owner, ::hashSetOf) += name }
  private fun reserveMethod(owner: String, name: String, desc: String) {
    methods.getOrPut(owner, ::hashSetOf) += name to desc
  }
}
