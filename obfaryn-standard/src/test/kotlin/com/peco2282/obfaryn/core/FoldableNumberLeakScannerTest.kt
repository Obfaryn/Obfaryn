package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.annotation.ObfuscationAnnotationPolicy as Policy
import com.peco2282.obfaryn.core.context.ObfuscationContext
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodNode

class FoldableNumberLeakScannerTest {
  private val SALT = 25214903917L            // 0x5DEECE66D, a high-value long

  private fun longMethod(name: String, annotation: String? = null) =
    MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, "()J", null, null).apply {
      annotation?.let { invisibleAnnotations = mutableListOf(AnnotationNode(it)) }
      instructions.add(LdcInsnNode(SALT))
      instructions.add(InsnNode(Opcodes.LRETURN))
      maxStack = 2
    }

  private fun smallIntMethod(name: String) =
    MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, "()I", null, null).apply {
      instructions.add(IntInsnNode(Opcodes.BIPUSH, 7))   // trivial, below the magnitude threshold
      instructions.add(InsnNode(Opcodes.IRETURN))
      maxStack = 1
    }

  private fun owner(name: String, classAnnotation: String? = null, vararg methods: MethodNode) =
    ClassNode().apply {
      version = Opcodes.V1_8
      access = Opcodes.ACC_PUBLIC
      this.name = name
      superName = "java/lang/Object"
      classAnnotation?.let { invisibleAnnotations = mutableListOf(AnnotationNode(it)) }
      this.methods.addAll(methods)
    }

  private fun scan(vararg nodes: ClassNode) =
    FoldableNumberLeakScanner.scan(
      ObfuscationContext(nodes.associateByTo(LinkedHashMap()) { it.name }, linkedMapOf()),
      applicationRoots = emptyList())

  @Test fun `high-value numeric constant in ordinary method is reported`() {
    val f = scan(owner("app/Engine", null, longMethod("sign")))
    assertEquals(listOf("app/Engine"), f.owners)
    assertTrue(f.virtualizeInitOwners.isEmpty())
    val msg = FoldableNumberLeakScanner.message(f)
    assertTrue(msg.contains("app.Engine"), msg)
    assertTrue(msg.contains("--externalize-numbers"), msg)
  }

  @Test fun `salt in a Virtualize class constructor is flagged as the false-VM case`() {
    val f = scan(owner("app/Sig", Policy.VIRTUALIZE, longMethod("<init>")))
    assertEquals(listOf("app/Sig"), f.owners)
    assertEquals(listOf("app/Sig"), f.virtualizeInitOwners)
    val msg = FoldableNumberLeakScanner.message(f)
    assertTrue(msg.contains("@Virtualize"), msg)
    assertTrue(msg.contains("constructor"), msg)
  }

  @Test fun `HotPath-exempt method is not reported here (HotPathLeakScanner covers it)`() {
    val f = scan(owner("app/Hot", null, longMethod("hot", Policy.HOT_PATH)))
    assertTrue(f.isEmpty, "a @HotPath method keeps its plaintext constant, not a foldable expression")
  }

  @Test fun `NoObfuscation method is not reported`() {
    val f = scan(owner("app/Skip", null, longMethod("m", Policy.NO_OBFUSCATION)))
    assertTrue(f.isEmpty)
  }

  @Test fun `trivial small int is not reported`() {
    val f = scan(owner("app/Trivial", null, smallIntMethod("size")))
    assertTrue(f.isEmpty)
  }

  @Test fun `application roots exclude library classes`() {
    val f = FoldableNumberLeakScanner.scan(
      ObfuscationContext(linkedMapOf("lib/Other" to owner("lib/Other", null, longMethod("x"))), linkedMapOf()),
      applicationRoots = listOf("app"))
    assertTrue(f.isEmpty)
  }
}
