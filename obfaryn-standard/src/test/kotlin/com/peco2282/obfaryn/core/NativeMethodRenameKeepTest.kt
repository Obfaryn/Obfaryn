package com.peco2282.obfaryn.core

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.writeText

/**
 * Pins the renamer's native-boundary contract: a class that declares at least one `native` method
 * keeps its class name (the FQCN), its field names, its native method names and its non-overridable
 * (static/private) method names, so a hand-written JNI library keeps working with the default
 * `Java_<pkg>_<Class>_<method>` link symbols and with `GetFieldID`-by-name lookups. This is automatic
 * (no flag or `--keep` rule) and must not silently regress. The one deliberate boundary: an
 * overridable instance method on the native class is still renamed in lock-step with its inheritance
 * family (required for override correctness), so native→Java callbacks to such a method need an
 * explicit keep. A sibling class in the same package with no native method is still fully renamed, so
 * the keep is specific to the native-declaring class, not a blanket opt-out of the package.
 */
class NativeMethodRenameKeepTest {
  @TempDir lateinit var dir: Path

  @Test fun nativeBearingClassKeepsClassMethodAndFieldNames() {
    val srcDir = dir.resolve("src/jni")
    Files.createDirectories(srcDir)
    srcDir.resolve("WithNative.java").writeText("""
      package jni;
      public class WithNative {
        public int nativeField = 7;
        public native int nativeCompute(int x);
        public int instanceHelper(int x) { return x + 1; }
        public static int staticHelper(int x) { return x + 2; }
      }
    """.trimIndent())
    srcDir.resolve("PlainHelper.java").writeText("""
      package jni;
      public class PlainHelper {
        public int plainField = 3;
        public int plainMethod() { return plainField; }
      }
    """.trimIndent())
    // An entrypoint establishes `jni` as an application package root, so sibling classes are in scope
    // for renaming (bundled classes outside a known root keep their names regardless).
    srcDir.resolve("App.java").writeText("""
      package jni;
      public class App { public static void main(String[] args) {} }
    """.trimIndent())
    val classes = dir.resolve("classes")
    Files.createDirectories(classes)
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(),
      srcDir.resolve("WithNative.java").toString(), srcDir.resolve("PlainHelper.java").toString(),
      srcDir.resolve("App.java").toString()))
    val input = dir.resolve("input.jar")
    JarOutputStream(Files.newOutputStream(input)).use { jar ->
      Files.walk(classes).use { files -> files.filter(Files::isRegularFile).forEach { file ->
        val name = classes.relativize(file).toString().replace('\\', '/')
        jar.putNextEntry(JarEntry(name)); jar.write(Files.readAllBytes(file)); jar.closeEntry()
      } }
      jar.putNextEntry(JarEntry("META-INF/MANIFEST.MF"))
      jar.write("Manifest-Version: 1.0\r\nMain-Class: jni.App\r\n\r\n".toByteArray())
      jar.closeEntry()
    }
    val output = dir.resolve("output.jar")
    val map = dir.resolve("mapping.txt")
    val result = Obfuscator(ObfuscationConfig(seed = 23, verifyOutput = true)).obfuscate(input, output, map)
    assertTrue(result.classesRenamed > 0, "expected the control class to be renamed, proving renaming ran")
    val lines = Files.readAllLines(map)
    val dump = lines.joinToString("\n")

    // The native-declaring class keeps its FQCN: no mapping line renames it to a different name.
    assertFalse(lines.any { it.startsWith("jni/WithNative -> ") && !it.endsWith(" -> jni/WithNative") },
      "native-declaring class must keep its name\n$dump")
    // The JNI link symbol is stable: the native method name is kept (so is the default
    // Java_<pkg>_<Class>_<method> entry point) and so is the field name (GetFieldID-by-name).
    assertFalse(lines.any { it.startsWith("  jni/WithNative.nativeCompute(I)I -> ") }, "native method name must be kept\n$dump")
    assertFalse(lines.any { it.startsWith("  jni/WithNative.nativeField:I -> ") }, "field name must be kept\n$dump")
    // Non-overridable (static) methods of the native class are kept too.
    assertFalse(lines.any { it.startsWith("  jni/WithNative.staticHelper(I)I -> ") }, "static method name must be kept\n$dump")
    // Boundary of the contract (asserted, not incidental): an OVERRIDABLE instance method on the
    // native class is still renamed through its inheritance family — it MUST be, so an override stays
    // name-aligned with the supertype it implements (otherwise AbstractMethodError). Native code that
    // looks such a method up by name via GetMethodID therefore needs an explicit --keep; the native
    // method itself and the class/field names above are what default JNI linkage relies on.
    assertTrue(lines.any { it.startsWith("  jni/WithNative.instanceHelper(I)I -> ") },
      "an overridable instance method is renamed via its family; this documents the contract boundary\n$dump")

    // The sibling class with no native method is still renamed (the keep is specific, not blanket).
    assertTrue(lines.any { it.startsWith("jni/PlainHelper -> ") && !it.endsWith(" -> jni/PlainHelper") },
      "non-native sibling class should be renamed\n$dump")

    // The shipped artifact proves the JNI link-symbol basis survives: the native class's entry keeps
    // its path while the renamed sibling's original entry is gone.
    JarFile(output.toFile()).use { jar ->
      assertNotNull(jar.getJarEntry("jni/WithNative.class"), "native class entry must keep its path")
      assertNull(jar.getJarEntry("jni/PlainHelper.class"), "renamed sibling's original entry should be gone")
    }
  }
}
