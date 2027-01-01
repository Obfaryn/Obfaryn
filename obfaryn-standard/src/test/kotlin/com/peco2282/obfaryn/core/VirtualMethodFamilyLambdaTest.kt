package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.core.keep.KeepRules
import com.peco2282.obfaryn.core.rename.MemberKey
import com.peco2282.obfaryn.core.rename.RenameTransformer
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode

/**
 * Regression for the ambiguous-SAM rename bug (PV-027dccd62fa5): when two SAM-bearing override
 * families collide on one `(owner, name)` — a generic interface's erased SAM and a narrowing override
 * declared in a subinterface — the `invokedynamic` name cannot be renamed unambiguously (an indy
 * carries only the SAM's name, not its descriptor), so renaming the method *declarations* would link
 * a lambda whose SAM no longer exists under that name and throw `AbstractMethodError`. The families
 * must therefore keep their ORIGINAL names. A non-colliding SAM must still be renamed.
 */
class VirtualMethodFamilyLambdaTest {
  private fun iface(name: String, supers: List<String>, methodName: String, desc: String): ClassNode =
    ClassNode().apply {
      version = Opcodes.V1_8
      access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_INTERFACE
      this.name = name
      superName = "java/lang/Object"
      interfaces = supers
      methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, methodName, desc, null, null))
    }

  @Test fun `colliding generic-narrowing SAM families keep their original names`() {
    // Base<T> { void accept(T); } erases to accept(Object)V; Sub extends Base<String> declares the
    // narrowing accept(String)V. Both abstract SAMs collide on (Sub, "accept").
    val base = iface("Base", emptyList(), "accept", "(Ljava/lang/Object;)V")
    val sub = iface("Sub", listOf("Base"), "accept", "(Ljava/lang/String;)V")
    // A lone, non-colliding SAM that must still be renamed (guards against over-blocking).
    val solo = iface("Solo", emptyList(), "run", "()V")

    val context = ObfuscationContext(
      linkedMapOf("Base" to base, "Sub" to sub, "Solo" to solo), linkedMapOf(),
    )
    val rename = RenameTransformer(
      ObfuscationConfig(renameClasses = false, renameFields = false, renameMethods = true), KeepRules(),
    )
    rename.transform(context)

    assertNull(rename.methodMapping[MemberKey("Base", "accept", "(Ljava/lang/Object;)V")]) {
      "Base.accept(Object) is part of an ambiguous SAM collision and must keep its original name"
    }
    assertNull(rename.methodMapping[MemberKey("Sub", "accept", "(Ljava/lang/String;)V")]) {
      "Sub.accept(String) is part of an ambiguous SAM collision and must keep its original name"
    }
    assertNotNull(rename.methodMapping[MemberKey("Solo", "run", "()V")]) {
      "a non-colliding SAM must still be renamed"
    }
  }
}
