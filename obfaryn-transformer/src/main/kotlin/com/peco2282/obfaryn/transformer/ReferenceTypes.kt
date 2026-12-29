package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.ObfuscationContext
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.BasicInterpreter
import org.objectweb.asm.tree.analysis.BasicValue
import org.objectweb.asm.tree.analysis.Frame

/** A reference known to have one of [types]; empty for `null` alone. */
internal class ReferenceValue(val types: Set<Type>) : BasicValue(Type.getObjectType("java/lang/Object")) {
  override fun equals(other: Any?) = other is ReferenceValue && types == other.types
  override fun hashCode() = types.hashCode()
}

/** Tracks the verification types of references without resolving any class hierarchy. */
internal class ReferenceTypeInterpreter : BasicInterpreter(Opcodes.ASM9) {
  override fun newValue(type: Type?): BasicValue? = when {
    type == null || type.sort != Type.OBJECT && type.sort != Type.ARRAY -> super.newValue(type)
    type == NULL_TYPE -> ReferenceValue(emptySet())
    else -> ReferenceValue(setOf(type))
  }

  override fun binaryOperation(insn: AbstractInsnNode, value1: BasicValue?, value2: BasicValue?): BasicValue? {
    if (insn.opcode != Opcodes.AALOAD || value1 !is ReferenceValue) return super.binaryOperation(insn, value1, value2)
    return ReferenceValue(value1.types.mapTo(linkedSetOf()) { type ->
      if (type.sort == Type.ARRAY) Type.getType(type.descriptor.substring(1)) else Type.getObjectType("java/lang/Object")
    })
  }

  override fun merge(value1: BasicValue?, value2: BasicValue?): BasicValue? = when {
    value1 == value2 -> value1
    value1 is ReferenceValue && value2 is ReferenceValue ->
      if (value1.types.containsAll(value2.types)) value1 else ReferenceValue(value1.types + value2.types)
    else -> BasicValue.UNINITIALIZED_VALUE
  }
}

/**
 * Restores the type a reference local had at each load once every block is entered from one dispatcher.
 *
 * Joining all blocks types a local slot as the common supertype of everything ever stored in it, so a slot
 * that javac reused for an unrelated variable becomes `Object` and its loads no longer verify.
 */
internal object DispatchedLocals {
  /**
   * Instructions to add after (or, for a load that is always `null`, in place of) each affected `ALOAD`,
   * or `null` when a required type cannot be determined and the method must not be dispatched.
   */
  fun repairs(
    context: ObfuscationContext, owner: ClassNode, method: MethodNode, frames: Array<Frame<BasicValue>?>,
  ): Map<AbstractInsnNode, AbstractInsnNode>? {
    val stored = HashMap<Int, MutableSet<Type>>()
    var slot = 0
    if (method.access and Opcodes.ACC_STATIC == 0) stored[slot++] = hashSetOf(Type.getObjectType(owner.name))
    for (type in Type.getArgumentTypes(method.desc)) {
      if (type.sort == Type.OBJECT || type.sort == Type.ARRAY) stored[slot] = hashSetOf(type)
      slot += type.size
    }
    val instructions = method.instructions.toArray()
    for ((index, insn) in instructions.withIndex()) {
      if (insn.opcode != Opcodes.ASTORE) continue
      val frame = frames[index] ?: continue
      val value = frame.getStack(frame.stackSize - 1) as? ReferenceValue ?: return null
      stored.getOrPut((insn as VarInsnNode).`var`) { hashSetOf() } += value.types
    }
    val repairs = HashMap<AbstractInsnNode, AbstractInsnNode>()
    for ((index, insn) in instructions.withIndex()) {
      if (insn.opcode != Opcodes.ALOAD) continue
      val frame = frames[index] ?: continue
      val local = (insn as VarInsnNode).`var`
      val types = (frame.getLocal(local) as? ReferenceValue ?: return null).types
      val joined = stored[local].orEmpty()
      if (types == joined) continue
      if (types.isEmpty()) {
        repairs[insn] = InsnNode(Opcodes.ACONST_NULL)
        continue
      }
      val type = types.singleOrNull() ?: commonSuperClass(context, types) ?: return null
      if (type.internalName == "java/lang/Object") continue
      val node = context.findClass((if (type.sort == Type.ARRAY) type.elementType else type)
        .let { if (it.sort == Type.OBJECT) it.internalName else "" })
      // The verifier accepts any reference where an interface is expected.
      if (type.sort == Type.OBJECT && node != null && node.access and Opcodes.ACC_INTERFACE != 0) continue
      // A cast resolves the class, which a value merely passed through a variable never had to.
      if (node != null && node.access and Opcodes.ACC_PUBLIC == 0 &&
        node.name.substringBeforeLast('/', "") != owner.name.substringBeforeLast('/', "")) return null
      repairs[insn] = TypeInsnNode(Opcodes.CHECKCAST, type.internalName)
    }
    return repairs
  }

  /** The nearest superclass shared by all [types], or `null` if it depends on classes outside the archive. */
  private fun commonSuperClass(context: ObfuscationContext, types: Set<Type>): Type? {
    if (types.any { it.sort != Type.OBJECT }) return null
    val chains = types.map { type ->
      generateSequence(type.internalName) { context.findClass(it)?.superName }.take(1000).toList()
    }
    val shared = chains.first().firstOrNull { name -> chains.all { name in it } } ?: return null
    return Type.getObjectType(shared)
  }
}
