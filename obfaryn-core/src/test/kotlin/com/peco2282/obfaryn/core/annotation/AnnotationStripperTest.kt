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
import org.objectweb.asm.tree.MethodNode

class AnnotationStripperTest {
  private val override = "Ljava/lang/Override;"

  private fun decider(
    keepObfuscation: Boolean = false,
    keep: List<String> = emptyList(),
    strip: List<String> = emptyList(),
    bundleStrip: Set<String> = emptySet(),
  ) = AnnotationStripper.decider(keepObfuscation, keep, strip, bundleStrip = bundleStrip)

  @Test fun normalizesFqcnAndDescriptor() {
    assertEquals("Lcom/foo/Bar;", AnnotationStripper.descriptor("com.foo.Bar"))
    assertEquals("Lcom/foo/Bar;", AnnotationStripper.descriptor("Lcom/foo/Bar;"))
  }

  @Test fun coreDefaultStripsObfarynOwnButNotOthers() {
    val d = decider()
    assertTrue(d("Lcom/peco2282/obfaryn/annotations/Protection;"), "Obfaryn's own annotations are stripped by default")
    assertTrue(d(Policy.HOT_PATH))
    assertFalse(d(override), "ordinary annotations are untouched")
  }

  @Test fun globalToggleKeepsObfarynOwn() {
    val d = decider(keepObfuscation = true)
    assertFalse(d(Policy.HOT_PATH))
    assertFalse(d("Lcom/peco2282/obfaryn/annotations/Protection;"))
  }

  @Test fun keepListOverridesCoreDefault() {
    val d = decider(keep = listOf(Policy.KEEP_NAME))
    assertFalse(d(Policy.KEEP_NAME), "explicit keep wins")
    assertTrue(d(Policy.HOT_PATH), "the rest of Obfaryn's own are still stripped")
  }

  @Test fun stripListBeatsGlobalKeepToggle() {
    val d = decider(keepObfuscation = true, strip = listOf("com.peco2282.obfaryn.annotations.Protection"))
    assertTrue(d("Lcom/peco2282/obfaryn/annotations/Protection;"), "explicit strip is more specific than the coarse keep toggle")
    assertFalse(d(Policy.HOT_PATH), "others kept by the toggle")
  }

  @Test fun stripListAddsUserAnnotation() {
    val d = decider(strip = listOf("com.foo.Bar"))
    assertTrue(d("Lcom/foo/Bar;"))
  }

  @Test fun bundleStripRemovesCompositeButExplicitKeepWins() {
    val d = decider(bundleStrip = setOf("Lapp/SecureHot;", "Lacme/Marker;"))
    assertTrue(d("Lapp/SecureHot;"), "a strip=true bundle's own usage is removed from output")
    assertTrue(d("Lacme/Marker;"), "a non-Obfaryn annotation a stripping bundle carries is removed")
    assertFalse(d(override), "unrelated annotations are untouched")
    val kept = decider(keep = listOf("app.SecureHot"), bundleStrip = setOf("Lapp/SecureHot;"))
    assertFalse(kept("Lapp/SecureHot;"), "an explicit keep (tier 1) overrides a bundle strip (tier 2)")
  }

  @Test fun rejectsOverlapBetweenKeepAndStrip() {
    assertThrows(IllegalArgumentException::class.java) {
      decider(keep = listOf("com.foo.Bar"), strip = listOf("Lcom/foo/Bar;"))
    }
  }

  @Test fun stripRemovesMatchingAnnotationsOnly() {
    val method = MethodNode(Opcodes.ACC_PUBLIC, "m", "()V", null, null).apply {
      invisibleAnnotations = mutableListOf(AnnotationNode("Lcom/peco2282/obfaryn/annotations/Protection;"), AnnotationNode(override))
    }
    val owner = ClassNode().apply {
      name = "app/User"
      invisibleAnnotations = mutableListOf(AnnotationNode(Policy.HOT_PATH))
      methods = mutableListOf(method)
    }
    AnnotationStripper.strip(listOf(owner), decider())
    assertTrue(owner.invisibleAnnotations.orEmpty().isEmpty(), "class @HotPath stripped")
    assertEquals(listOf(override), method.invisibleAnnotations.map { it.desc }, "only Obfaryn's own removed")
  }
}
