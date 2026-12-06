package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import com.peco2282.obfaryn.core.keep.KeepRules
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes.ACC_FINAL
import org.objectweb.asm.Opcodes.ACC_PUBLIC
import org.objectweb.asm.Opcodes.ACC_STATIC
import org.objectweb.asm.Opcodes.ALOAD
import org.objectweb.asm.Opcodes.ARETURN
import org.objectweb.asm.Opcodes.GETSTATIC
import org.objectweb.asm.Opcodes.H_INVOKESTATIC
import org.objectweb.asm.Opcodes.INVOKESTATIC
import org.objectweb.asm.Opcodes.V1_8
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Path
import java.util.jar.JarFile

/**
 * The opt-in experimental reflection scan deepened from a straight-line literal window to following
 * the name argument's dataflow. These tests pin the two capabilities that buys over the old scan: it
 * sees a `"com.app." + x` fragment regardless of whether javac compiled the concat to a
 * `StringBuilder` chain (Java 8) or a `makeConcatWithConstants` site (Java 9+, whose constants are
 * bootstrap arguments, invisible to a literal window) or read it from a `static final String`; and it
 * does **not** warn on an application-package literal that merely sits near the call without flowing
 * into its argument. It remains warn-only — nothing is kept automatically.
 */
class ReflectionScannerDynamicScanTest {
  @TempDir lateinit var dir: Path
  private val roots = listOf("com/app")

  private fun contextOf(vararg nodes: ClassNode) =
    ObfuscationContext(nodes.associateByTo(LinkedHashMap()) { it.name }, LinkedHashMap())

  private fun scan(context: ObfuscationContext) =
    ReflectionScanner.scan(context, KeepRules(), roots, experimentalDynamicScan = true)

  private fun nodesOf(jar: Path): Array<ClassNode> = JarFile(jar.toFile()).use { file ->
    file.entries().asSequence().filter { it.name.endsWith(".class") }.map { entry ->
      ClassNode().also { node -> file.getInputStream(entry).use { ClassReader(it).accept(node, 0) } }
    }.toList().toTypedArray()
  }

  private fun dynamicWarned(warnings: List<String>) =
    warnings.any { it.contains("dynamic reflective class reference") && it.contains("com.app") }

  @Test fun stringBuilderConcatFragmentIsSeen() {
    val jar = JavaJarFixture.compile(dir, mapOf("com/app/Dyn" to """
      package com.app;
      public final class Dyn {
        public static Class<?> build(String suffix) throws Exception {
          return Class.forName("com.app." + suffix);  // javac (release 8) -> StringBuilder chain
        }
      }
    """.trimIndent()))
    assertTrue(dynamicWarned(scan(contextOf(*nodesOf(jar))))) { "the flowing 'com.app.' fragment must be detected" }
  }

  @Test fun anApplicationLiteralThatDoesNotFlowIntoTheCallIsNotWarned() {
    val jar = JavaJarFixture.compile(dir, mapOf("com/app/Prec" to """
      package com.app;
      public final class Prec {
        public static Class<?> load(String fqcn) throws Exception {
          String ignored = "com.app.Ignored";   // an app-root literal, but never used as the name
          if (ignored.length() > fqcn.length()) throw new IllegalStateException();
          return Class.forName(fqcn);            // the name is a pure parameter -> no constant fragment
        }
      }
    """.trimIndent()))
    assertFalse(dynamicWarned(scan(contextOf(*nodesOf(jar))))) {
      "a literal that does not flow into the forName argument must not warn (precision over the old window)"
    }
  }

  @Test fun makeConcatWithConstantsRecipeFragmentIsSeen() {
    // Build `Class.forName("com.app." + suffix)` as a Java 9+ invokedynamic concat by hand: the
    // "com.app." fragment lives in the bootstrap recipe, which a straight-line LDC scan never sees.
    val concat = Handle(H_INVOKESTATIC, "java/lang/invoke/StringConcatFactory", "makeConcatWithConstants",
      "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
        "Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;", false)
    val node = classNode("com/app/Indy") { mv ->
      mv.visitVarInsn(ALOAD, 0)
      mv.visitInvokeDynamicInsn("makeConcatWithConstants", "(Ljava/lang/String;)Ljava/lang/String;", concat, "com.app.\u0001")
      mv.visitMethodInsn(INVOKESTATIC, "java/lang/Class", "forName", "(Ljava/lang/String;)Ljava/lang/Class;", false)
      mv.visitInsn(ARETURN)
    }
    assertTrue(dynamicWarned(scan(contextOf(node)))) { "the makeConcatWithConstants recipe fragment must be detected" }
  }

  @Test fun staticFinalStringConstantFragmentIsSeen() {
    val node = classNode("com/app/FieldCase", withConstantField = true) { mv ->
      mv.visitFieldInsn(GETSTATIC, "com/app/FieldCase", "PREFIX", "Ljava/lang/String;")
      mv.visitMethodInsn(INVOKESTATIC, "java/lang/Class", "forName", "(Ljava/lang/String;)Ljava/lang/Class;", false)
      mv.visitInsn(ARETURN)
    }
    assertTrue(dynamicWarned(scan(contextOf(node)))) { "a static final String fragment must be detected" }
  }

  private fun classNode(internalName: String, withConstantField: Boolean = false, body: (org.objectweb.asm.MethodVisitor) -> Unit): ClassNode {
    val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES)
    cw.visit(V1_8, ACC_PUBLIC or ACC_FINAL, internalName, null, "java/lang/Object", null)
    if (withConstantField) cw.visitField(ACC_PUBLIC or ACC_STATIC or ACC_FINAL, "PREFIX", "Ljava/lang/String;", null, "com.app.").visitEnd()
    cw.visitMethod(ACC_PUBLIC or ACC_STATIC, "resolve", "(Ljava/lang/String;)Ljava/lang/Class;", null, arrayOf("java/lang/Exception")).apply {
      visitCode(); body(this); visitMaxs(0, 0); visitEnd()
    }
    cw.visitEnd()
    return ClassNode().also { ClassReader(cw.toByteArray()).accept(it, 0) }
  }
}
