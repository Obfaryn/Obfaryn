package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import java.nio.file.Path

class AnnotationBundleAndStripTest {
  @TempDir lateinit var dir: Path

  private fun obfarynDescriptors(classes: List<ClassNode>): List<String> = classes.flatMap { owner ->
    (owner.visibleAnnotations.orEmpty() + owner.invisibleAnnotations.orEmpty()).map { it.desc } +
      owner.methods.flatMap { (it.visibleAnnotations.orEmpty() + it.invisibleAnnotations.orEmpty()).map { a -> a.desc } } +
      owner.fields.flatMap { (it.visibleAnnotations.orEmpty() + it.invisibleAnnotations.orEmpty()).map { a -> a.desc } }
  }.filter { it.startsWith("Lcom/peco2282/obfaryn/annotations/") }

  @Test fun stripsObfarynAnnotationsFromOutputByDefaultAndKeepsOnRequest() {
    val input = JavaJarFixture.compile(dir, mapOf("app/Marked" to """
      package app;
      import com.peco2282.obfaryn.annotations.*;
      public class Marked {
        @HotPath public static int hot(int n) { return n + 1; }
        @KeepName public static int field = 3;
      }
    """.trimIndent()))

    val stripped = dir.resolve("stripped.jar")
    Obfuscator(ObfuscationConfig(applicationPackages = listOf("app"), keep = listOf("app.Marked"),
      stringEncryption = false, numberObfuscation = false, seed = 1)).obfuscate(input, stripped)
    assertTrue(obfarynDescriptors(JavaJarFixture.classes(stripped)).isEmpty(),
      "Obfaryn's own annotations must not ride through to output by default")

    val kept = dir.resolve("kept.jar")
    Obfuscator(ObfuscationConfig(applicationPackages = listOf("app"), keep = listOf("app.Marked"),
      stringEncryption = false, numberObfuscation = false, seed = 1,
      keepObfuscationAnnotations = true)).obfuscate(input, kept)
    assertTrue(obfarynDescriptors(JavaJarFixture.classes(kept)).isNotEmpty(),
      "keepObfuscationAnnotations must retain them")
  }

  @Test fun bundleAnnotationDrivesBuiltInPolicyEndToEnd() {
    // @Raw is a user bundle aliasing @NoObfuscation; a method carrying it must keep its body (string
    // literal not encrypted), proving the bundle was expanded before policy resolution.
    val input = JavaJarFixture.compile(dir, mapOf(
      "app/Raw" to """
        package app;
        import com.peco2282.obfaryn.annotations.*;
        @ObfuscationBundle @NoObfuscation public @interface Raw {}
      """.trimIndent(),
      "app/Secret" to """
        package app;
        public class Secret {
          @Raw public static String reveal() { return "topsecret-literal"; }
          public static String other() { return "other-literal"; }
        }
      """.trimIndent(),
    ))
    val output = dir.resolve("bundle.jar")
    Obfuscator(ObfuscationConfig(applicationPackages = listOf("app"), keep = listOf("app.Secret"),
      stringEncryption = true, numberObfuscation = false, seed = 1)).obfuscate(input, output)

    val secret = JavaJarFixture.classes(output).single { it.name == "app/Secret" }
    fun literals(method: String) = secret.methods.single { it.name == method }.instructions.toArray()
      .filterIsInstance<LdcInsnNode>().map { it.cst }
    assertTrue("topsecret-literal" in literals("reveal"),
      "@Raw bundle should expand to @NoObfuscation and keep the literal unencrypted")
    assertFalse("other-literal" in literals("other"),
      "a non-annotated method should still have its string encrypted")
  }
}
