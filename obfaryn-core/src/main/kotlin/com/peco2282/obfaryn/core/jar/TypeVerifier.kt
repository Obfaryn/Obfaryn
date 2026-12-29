package com.peco2282.obfaryn.core.jar

import com.peco2282.obfaryn.bytecode.ClassHierarchy
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.BasicValue
import org.objectweb.asm.tree.analysis.SimpleVerifier

/**
 * Checks that every reference in a method body has a type the JVM verifier accepts where it is used.
 *
 * ASM's writer-side check treats all references alike, so a body that passes a `String` slot as an
 * `Integer` is written without complaint and rejected only when the class is loaded. Types come from
 * [hierarchy] and nothing is loaded. A method that needs a class [hierarchy] cannot resolve is not judged:
 * a missing optional dependency is not an invalid body.
 */
internal class TypeVerifier(private val hierarchy: ClassHierarchy) {
  private class Unresolved(name: String) : RuntimeException(name, null, false, false)

  /** Throws [IllegalStateException] naming the first method of [owner] with a mistyped reference. */
  fun verify(owner: ClassNode) {
    for (method in owner.methods) {
      if (method.access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) != 0 || method.instructions.size() == 0) continue
      val maxStack = method.maxStack
      val maxLocals = method.maxLocals
      try {
        Analyzer(Interpreter()).analyzeAndComputeMaxs(owner.name, method)
      } catch (failure: AnalyzerException) {
        if (generateSequence<Throwable>(failure) { it.cause }.any { it is Unresolved }) continue
        throw IllegalStateException("${method.name}${method.desc} would be rejected by the JVM verifier: ${failure.message}", failure)
      } finally {
        method.maxStack = maxStack
        method.maxLocals = maxLocals
      }
    }
  }

  private inner class Interpreter : SimpleVerifier(Opcodes.ASM9, null, null, null, false) {
    private fun info(type: Type) = hierarchy.lookup(type.internalName) ?: throw Unresolved(type.internalName)

    override fun isInterface(type: Type): Boolean = type.sort == Type.OBJECT && info(type).isInterface

    override fun getSuperClass(type: Type): Type? =
      if (type.sort == Type.ARRAY) Type.getObjectType("java/lang/Object")
      else info(type).superName?.let(Type::getObjectType)

    override fun isAssignableFrom(type1: Type, type2: Type): Boolean {
      if (type1 == type2 || type1.descriptor == "Ljava/lang/Object;") return true
      // As in the JVM, any reference (or array of them) is accepted where an interface is expected.
      if (type1.sort == Type.OBJECT && isInterface(type1)) return true
      if (type1.sort == Type.ARRAY && type2.sort == Type.ARRAY) {
        val component1 = Type.getType(type1.descriptor.substring(1))
        val component2 = Type.getType(type2.descriptor.substring(1))
        return component1.sort >= Type.ARRAY && component2.sort >= Type.ARRAY && isAssignableFrom(component1, component2)
      }
      if (type1.sort != Type.OBJECT || type2.sort != Type.OBJECT) return false
      var current: Type? = type2
      while (current != null) {
        if (current == type1) return true
        current = getSuperClass(current)
      }
      return false
    }

    // The inherited version falls back to loading both classes after a failed assignability check.
    override fun isSubTypeOf(value: BasicValue, expected: BasicValue): Boolean {
      val type = value.type ?: return expected.type == null
      val target = expected.type ?: return false
      if (type == target) return true
      if (type.sort < Type.ARRAY || target.sort < Type.ARRAY) return false
      return type == NULL_TYPE || isAssignableFrom(target, type)
    }

    override fun getClass(type: Type): Class<*> = throw Unresolved(type.internalName)
  }
}
