package com.peco2282.obfaryn.core.annotation

import com.peco2282.obfaryn.api.annotation.ObfuscationAnnotationPolicy as Policy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldNode
import org.objectweb.asm.tree.MethodNode

class AnnotationBundleExpanderTest {
  private fun descOf(internalName: String) = "L$internalName;"

  /** An `annotation class` declaration carrying [own] on its invisible list. */
  private fun declaration(internalName: String, vararg own: String) = ClassNode().apply {
    name = internalName
    access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ANNOTATION or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT
    invisibleAnnotations = own.map { AnnotationNode(it) }.toMutableList()
  }

  private fun bundle(internalName: String, vararg carried: String) =
    declaration(internalName, Policy.OBFUSCATION_BUNDLE, *carried)

  /** A bundle whose `@ObfuscationBundle(strip = true)` marker carries [carried]. */
  private fun strippingBundle(internalName: String, vararg carried: String) = ClassNode().apply {
    name = internalName
    access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ANNOTATION or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT
    invisibleAnnotations = (listOf(AnnotationNode(Policy.OBFUSCATION_BUNDLE).apply {
      values = mutableListOf("strip", true)
    }) + carried.map { AnnotationNode(it) }).toMutableList()
  }

  private fun methodWith(vararg annotations: String) = MethodNode(Opcodes.ACC_PUBLIC, "m", "()V", null, null).apply {
    invisibleAnnotations = annotations.map { AnnotationNode(it) }.toMutableList()
  }

  private fun owner(method: MethodNode) = ClassNode().apply {
    name = "app/User"
    methods = mutableListOf(method)
  }

  private fun resolverOf(vararg declarations: ClassNode): (String) -> ClassNode? {
    val byName = declarations.associateBy { it.name }
    return { byName[it] }
  }

  private fun descriptors(method: MethodNode) =
    (method.visibleAnnotations.orEmpty() + method.invisibleAnnotations.orEmpty()).map { it.desc }

  @Test fun expandsBundleIntoCarriedAnnotations() {
    val secureHot = bundle("app/SecureHot", Policy.HOT_PATH)
    val method = methodWith(descOf("app/SecureHot"))
    AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(secureHot))
    assertTrue(Policy.HOT_PATH in descriptors(method), "carried @HotPath should be injected")
    assertTrue(descOf("app/SecureHot") in descriptors(method), "the bundle usage itself is left in place")
  }

  @Test fun directAnnotationIsNotDuplicated() {
    val secureHot = bundle("app/SecureHot", Policy.HOT_PATH)
    val method = methodWith(descOf("app/SecureHot"), Policy.HOT_PATH)
    AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(secureHot))
    assertEquals(1, descriptors(method).count { it == Policy.HOT_PATH }, "direct @HotPath must not be duplicated")
  }

  @Test fun expandsOnFields() {
    val keep = bundle("app/Keep", Policy.KEEP_NAME)
    val field = FieldNode(Opcodes.ACC_PRIVATE, "f", "I", null, null).apply {
      invisibleAnnotations = mutableListOf(AnnotationNode(descOf("app/Keep")))
    }
    val owner = ClassNode().apply { name = "app/User"; fields = mutableListOf(field) }
    AnnotationBundleExpander.expand(listOf(owner), resolverOf(keep))
    assertTrue((field.visibleAnnotations.orEmpty() + field.invisibleAnnotations.orEmpty()).any { it.desc == Policy.KEEP_NAME })
  }

  @Test fun recursesIntoNestedBundles() {
    val inner = bundle("app/Inner", Policy.HOT_PATH)
    val outer = bundle("app/Outer", descOf("app/Inner"))
    val method = methodWith(descOf("app/Outer"))
    AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(inner, outer))
    assertTrue(Policy.HOT_PATH in descriptors(method), "nested bundle's @HotPath should reach the method")
  }

  @Test fun toleratesCycles() {
    val a = bundle("app/A", descOf("app/B"), Policy.HOT_PATH)
    val b = bundle("app/B", descOf("app/A"))
    val method = methodWith(descOf("app/A"))
    AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(a, b))
    assertTrue(Policy.HOT_PATH in descriptors(method))
  }

  @Test fun excludesStructuralMeta() {
    val secureHot = bundle("app/SecureHot", Policy.HOT_PATH, "Lkotlin/Metadata;", "Ljava/lang/annotation/Retention;")
    val method = methodWith(descOf("app/SecureHot"))
    AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(secureHot))
    assertFalse("Lkotlin/Metadata;" in descriptors(method), "kotlin.Metadata must not be carried")
    assertFalse("Ljava/lang/annotation/Retention;" in descriptors(method), "@Retention must not be carried")
    assertFalse(Policy.OBFUSCATION_BUNDLE in descriptors(method), "the marker must not be carried")
  }

  @Test fun leavesNonBundleAnnotationUntouched() {
    val plain = declaration("app/Plain", Policy.HOT_PATH) // no @ObfuscationBundle marker
    val method = methodWith(descOf("app/Plain"))
    AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(plain))
    assertFalse(Policy.HOT_PATH in descriptors(method), "a non-bundle annotation is not expanded")
    assertEquals(listOf(descOf("app/Plain")), descriptors(method))
  }

  @Test fun leavesUnresolvedAnnotationUntouched() {
    val method = methodWith(descOf("unknown/Thing"))
    AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf()) // nothing resolves
    assertEquals(listOf(descOf("unknown/Thing")), descriptors(method))
  }

  @Test fun stripFalseBundleAsksToRemoveNothing() {
    val secureHot = bundle("app/SecureHot", Policy.HOT_PATH)
    val method = methodWith(descOf("app/SecureHot"))
    val strip = AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(secureHot))
    assertTrue(strip.isEmpty(), "a strip=false bundle (the default) contributes no output-strip targets")
  }

  @Test fun stripTrueBundleRemovesItsOwnUsageButStillExpands() {
    val secureHot = strippingBundle("app/SecureHot", Policy.HOT_PATH)
    val method = methodWith(descOf("app/SecureHot"))
    val strip = AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(secureHot))
    assertTrue(descOf("app/SecureHot") in strip, "the composite usage is marked for output removal")
    assertFalse(Policy.HOT_PATH in strip, "an Obfaryn carried annotation follows the default policy, not the bundle set")
    assertTrue(Policy.HOT_PATH in descriptors(method), "@HotPath is still injected so passes can read it")
  }

  @Test fun stripTrueBundleRemovesCarriedNonObfarynAnnotation() {
    val secureHot = strippingBundle("app/SecureHot", descOf("acme/Marker"))
    val method = methodWith(descOf("app/SecureHot"))
    val strip = AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(secureHot))
    assertTrue(descOf("acme/Marker") in strip, "a non-Obfaryn carried annotation is removed by a stripping bundle")
  }

  @Test fun stripPropagatesThroughNesting() {
    val inner = bundle("app/Inner", descOf("acme/Marker"))         // strip = false
    val outer = strippingBundle("app/Outer", descOf("app/Inner"))  // strip = true
    val method = methodWith(descOf("app/Outer"))
    val strip = AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(inner, outer))
    assertTrue(descOf("app/Outer") in strip, "the stripping bundle's own usage is removed")
    assertTrue(descOf("app/Inner") in strip, "a nested bundle reached under a stripping bundle is removed")
    assertTrue(descOf("acme/Marker") in strip, "annotations reached under a stripping bundle are removed")
  }

  @Test fun rejectsSelfConflictingBundleNamingIt() {
    val bad = bundle("app/Bad", Policy.VIRTUALIZE, Policy.HOT_PATH)
    val method = methodWith(descOf("app/Bad"))
    val error = assertThrows(IllegalArgumentException::class.java) {
      AnnotationBundleExpander.expand(listOf(owner(method)), resolverOf(bad))
    }
    assertTrue(error.message!!.contains("Bad"), "conflict message should name the bundle: ${error.message}")
  }
}
