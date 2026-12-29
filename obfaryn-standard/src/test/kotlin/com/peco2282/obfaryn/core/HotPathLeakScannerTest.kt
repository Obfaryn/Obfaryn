package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.annotation.ObfuscationAnnotationPolicy as Policy
import com.peco2282.obfaryn.core.context.ObfuscationContext
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodNode

class HotPathLeakScannerTest {
  private val CRC_POLY = -306674912          // 0xEDB88320, abs >= 256
  private val MIX_MAGIC = -4658895280553007687L
  private val SECRET = "ACME-LICENSE-DOMAIN"

  private fun stringMethod(name: String, annotation: String? = null) =
    MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, "()Ljava/lang/String;", null, null).apply {
      annotation?.let { invisibleAnnotations = mutableListOf(AnnotationNode(it)) }
      instructions.add(LdcInsnNode(SECRET))
      instructions.add(InsnNode(Opcodes.ARETURN))
      maxStack = 1
    }

  private fun numberMethod(name: String, annotation: String? = null) =
    MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, "()J", null, null).apply {
      annotation?.let { invisibleAnnotations = mutableListOf(AnnotationNode(it)) }
      instructions.add(LdcInsnNode(MIX_MAGIC))
      instructions.add(InsnNode(Opcodes.LRETURN))
      maxStack = 2
    }

  private fun owner(name: String, classAnnotation: String? = null, withConstantField: Boolean = false,
    vararg methods: MethodNode) = ClassNode().apply {
    version = Opcodes.V1_8
    access = Opcodes.ACC_PUBLIC
    this.name = name
    superName = "java/lang/Object"
    classAnnotation?.let { invisibleAnnotations = mutableListOf(AnnotationNode(it)) }
    if (withConstantField) fields.add(FieldNode(
      Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL, "POLY", "I", null, CRC_POLY))
    this.methods.addAll(methods)
  }

  private fun scan(vararg nodes: ClassNode, strings: Boolean = true, numbers: Boolean = true) =
    HotPathLeakScanner.scan(
      ObfuscationContext(nodes.associateByTo(LinkedHashMap()) { it.name }, linkedMapOf()),
      applicationRoots = emptyList(), strings = strings, numbers = numbers)

  @Test fun `class HotPath with high-value literals and constant field warns`() {
    val node = owner("sample/Hot", Policy.HOT_PATH, withConstantField = true,
      stringMethod("domain"), numberMethod("mix"))
    val warnings = scan(node)
    assertEquals(1, warnings.size)
    val w = warnings.single().message
    assertTrue(w.contains("@HotPath"), w)
    assertTrue(w.contains("sample.Hot"), w)
    assertTrue(w.contains("string literal"), w)
    assertTrue(w.contains("numeric constant"), w)
  }

  @Test fun `method-level HotPath on an otherwise plain class warns`() {
    val node = owner("sample/Mixed", null, false,
      stringMethod("hot", Policy.HOT_PATH), numberMethod("cold"))
    // Only the @HotPath method's string leaks; the cold method's number would be obfuscated normally.
    val warnings = scan(node)
    assertEquals(1, warnings.size)
    assertTrue(warnings.single().message.contains("string literal"))
  }

  @Test fun `no HotPath means no warning even with high-value literals`() {
    val node = owner("sample/Plain", classAnnotation = null, withConstantField = true,
      stringMethod("domain"), numberMethod("mix"))
    assertTrue(scan(node).isEmpty())
  }

  @Test fun `a method Virtualize overrides class HotPath and is not flagged`() {
    val node = owner("sample/HotButVm", Policy.HOT_PATH, false,
      numberMethod("vm", Policy.VIRTUALIZE))
    assertTrue(scan(node).isEmpty())
  }

  @Test fun `disabling both passes produces no warnings`() {
    val node = owner("sample/Hot", Policy.HOT_PATH, withConstantField = true, numberMethod("mix"))
    assertTrue(scan(node, strings = false, numbers = false).isEmpty())
  }

  @Test fun `trivial small ints and short strings are not flagged`() {
    val trivial = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "loop", "()I", null, null).apply {
      instructions.add(IntInsnNode(Opcodes.BIPUSH, 42))   // small int
      instructions.add(InsnNode(Opcodes.IRETURN))
      maxStack = 1
    }
    val node = owner("sample/Hot", Policy.HOT_PATH, false, trivial)
    assertTrue(scan(node).isEmpty())
  }
}
