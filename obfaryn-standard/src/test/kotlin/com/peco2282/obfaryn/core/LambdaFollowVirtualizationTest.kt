package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.annotation.ObfuscationAnnotationPolicy
import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.core.transformer.VirtualizationAnalyzer
import com.peco2282.obfaryn.core.transformer.VirtualizationSelectionMode
import com.peco2282.obfaryn.core.transformer.VirtualizationTransformer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.writeText

/**
 * OSS-6 follow-virtualization. A hot method's logic often lives in a lambda the compiler lowers to a
 * private synthetic body (`lambda$...`), which a class- or method-level `@Virtualize` does not reach;
 * hand-extracting it to a named method is the only pre-OSS-6 workaround. With follow enabled, the
 * synthetic body of a lambda created inside a selected method is pulled into virtualization by owner
 * analysis (here the `LambdaMetafactory` implementation handle of a Java `invokedynamic` lambda).
 *
 * `run` and `opt` are selected (each creates a lambda; the method itself is `invokedynamic`, so only
 * the followed body is eligible). `opt`'s lambda carries the per-lambda opt-out marker and must stay
 * plain; `hot` is not selected, so its lambda must not be followed (the `@HotPath`/`@NoVirtualize`
 * propagation path: an unselected enclosing method does not seed follow).
 */
class LambdaFollowVirtualizationTest {
  @TempDir lateinit var dir: Path

  private fun compile(): ClassNode {
    val source = dir.resolve("Calc.java")
    source.writeText(
      """
      import java.util.function.IntUnaryOperator;
      public class Calc {
        public static int run(int n) { IntUnaryOperator f = x -> x * 7 + 3; return f.applyAsInt(n); }
        public static int opt(int n) { IntUnaryOperator f = x -> x * 2 + 5; return f.applyAsInt(n); }
        public static int hot(int n) { IntUnaryOperator f = x -> x + 100; return f.applyAsInt(n); }
      }
      """.trimIndent(),
    )
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "--release", "17", "-d", dir.toString(), source.toString()))
    val node = ClassNode()
    ClassReader(Files.readAllBytes(dir.resolve("Calc.class"))).accept(node, 0)
    return node
  }

  // javac's lambda suffix is a per-class global counter (lambda$run$0, lambda$opt$1, ...), so resolve
  // each lambda body by its enclosing method's LambdaMetafactory implementation handle, not by name.
  private fun lambda(node: ClassNode, enclosing: String): String =
    (node.methods.single { it.name == enclosing }.instructions.toArray()
      .filterIsInstance<InvokeDynamicInsnNode>()
      .first { it.bsm.owner == "java/lang/invoke/LambdaMetafactory" }.bsmArgs[1] as Handle).name

  // A lambda expression cannot hold @NoVirtualize (Kotlin expression annotations are source-only), so
  // the per-lambda opt-out is a marker CALL in the body. Inject it directly rather than compile the
  // fixture against the (normally compile-scoped, output-stripped) annotations jar.
  private fun injectMarker(node: ClassNode, enclosing: String) {
    node.methods.single { it.name == lambda(node, enclosing) }.instructions.insert(
      MethodInsnNode(Opcodes.INVOKESTATIC, ObfuscationAnnotationPolicy.NO_VIRTUALIZE_MARKER_OWNER,
        ObfuscationAnnotationPolicy.NO_VIRTUALIZE_MARKER_NAME,
        ObfuscationAnnotationPolicy.NO_VIRTUALIZE_MARKER_DESCRIPTOR, false))
  }

  private val selectors = listOf("Calc\\.run\\(I\\)I", "Calc\\.opt\\(I\\)I")

  private fun selected(node: ClassNode, follow: Boolean): Set<String> =
    VirtualizationAnalyzer(selectors, followLambdas = follow).analyze(listOf(node))
      .methods.filter { it.selected }.map { it.identity }.toSet()

  @Test fun `follow selects an indy lambda body but not an opted-out or unselected one`() {
    val node = compile()
    injectMarker(node, "opt")
    val sel = selected(node, follow = true)
    assertTrue("Calc.${lambda(node, "run")}(I)I" in sel) { sel.toString() }
    assertFalse("Calc.${lambda(node, "opt")}(I)I" in sel) { sel.toString() }
    assertFalse("Calc.${lambda(node, "hot")}(I)I" in sel) { sel.toString() }
  }

  @Test fun `without follow no lambda body is selected`() {
    val sel = selected(compile(), follow = false)
    assertFalse(sel.any { it.contains("lambda") }) { sel.toString() }
  }

  @Test fun `transform virtualizes the followed lambda, strips the marker, and preserves behavior`() {
    // Baseline without follow: only the selected methods (run, opt) are virtualized, no lambda body.
    val baseline = ObfuscationContext(linkedMapOf("Calc" to compile()), linkedMapOf())
    val without = VirtualizationTransformer(selectors, Random(7),
      mode = VirtualizationSelectionMode.ELIGIBLE, followLambdas = false).also { it.transform(baseline) }.count

    val node = compile()
    val runLambda = lambda(node, "run")
    val optLambda = lambda(node, "opt")
    val hotLambda = lambda(node, "hot")
    injectMarker(node, "opt")
    val context = ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
    val transformer = VirtualizationTransformer(selectors, Random(7),
      mode = VirtualizationSelectionMode.ELIGIBLE, followLambdas = true)
    transformer.transform(context)
    val calc = context.classes.getValue("Calc")
    fun body(name: String) = calc.methods.single { it.name == name }.instructions.toArray()
    // Follow added exactly one method: run's lambda. opt's lambda is opted out, hot's is not followed.
    assertEquals(without + 1, transformer.count) { "expected one followed lambda added over $without" }
    assertTrue(body(runLambda).any { it is MethodInsnNode && it.name.startsWith("execute") }) { "run lambda not virtualized" }
    assertFalse(body(optLambda).any { it is MethodInsnNode && it.name.startsWith("execute") }) { "opt lambda should be opted out" }
    assertFalse(body(hotLambda).any { it is MethodInsnNode && it.name.startsWith("execute") }) { "hot lambda should not be followed" }
    assertFalse(body(optLambda).any {
      it is MethodInsnNode && it.owner == ObfuscationAnnotationPolicy.NO_VIRTUALIZE_MARKER_OWNER
    }) { "marker not stripped" }

    val jar = dir.resolve("virtual.jar")
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      for (entry in context.classes.values) {
        val writer = ClassWriter(0)
        entry.accept(writer)
        out.putNextEntry(JarEntry("${entry.name}.class"))
        out.write(writer.toByteArray())
        out.closeEntry()
      }
    }
    URLClassLoader(arrayOf(dir.toUri().toURL()), platformClassLoader()).use { original ->
      URLClassLoader(arrayOf(jar.toUri().toURL()), platformClassLoader()).use { transformed ->
        val before = original.loadClass("Calc")
        val after = transformed.loadClass("Calc")
        for (name in listOf("run", "opt", "hot")) for (value in listOf(-7, -1, 0, 1, 42, 65535)) {
          assertEquals(before.getMethod(name, Int::class.javaPrimitiveType).invoke(null, value),
            after.getMethod(name, Int::class.javaPrimitiveType).invoke(null, value), "$name($value)")
        }
      }
    }
  }
}
