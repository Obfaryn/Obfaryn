package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path

/**
 * Differential coverage for an inherited `static` method referenced through a SUBCLASS owner.
 * `javac` emits the subclass as the instruction owner for `Sub.foo()` (and for an unqualified
 * `foo()` inside `Sub`) even when `foo` is declared on `Base`. The renamer records the new name only
 * under the declaring owner and resolves a reference by its exact owner, so renaming `Base.foo` while
 * the call site says `Sub.foo` used to leave the call pointing at the old name — a `NoSuchMethodError`
 * at run time. The fix keeps non-private static methods of a class that has descendants (mirroring the
 * non-private field guard); this pins that behavior end to end.
 */
class InheritedStaticMethodDifferentialTest {
  @TempDir lateinit var dir: Path

  private fun fixture(): Path = JavaJarFixture.compile(dir, mapOf(
    "contract/Workload" to """
      package contract;
      public interface Workload { String run(int scenario, int arg) throws Exception; }
    """.trimIndent(),
    "app/Base" to """
      package app;
      public class Base {
        public static String tag(int x) { return "tag:" + (x * 3 + 1); }
        static int blend(int x) { return (x ^ 0x5A) + 7; }
      }
    """.trimIndent(),
    "app/Sub" to """
      package app;
      public class Sub extends Base {
        // Inherits tag/blend; an unqualified call here also compiles to owner = Sub.
        String viaUnqualified(int x) { return tag(x) + ":" + blend(x); }
      }
    """.trimIndent(),
    "app/Harness" to """
      package app;
      public final class Harness implements contract.Workload {
        public String run(int scenario, int arg) {
          switch (scenario) {
            case 0: return app.Sub.tag(arg);                 // invokestatic owner = app/Sub (inherited)
            case 1: return app.Base.tag(arg);                // invokestatic owner = app/Base (declared)
            case 2: return new Sub().viaUnqualified(arg);    // unqualified call inside Sub, owner = app/Sub
            default: return app.Sub.tag(arg) + "#" + app.Base.tag(arg) + "#" + Integer.toString(app.Sub.blend(arg));
          }
        }
      }
    """.trimIndent(),
  ))

  private val args = intArrayOf(Int.MIN_VALUE, -97, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE)

  @Test fun inheritedStaticCalledThroughSubclassIsPreservedUnderRename() {
    val input = fixture()
    val config = ObfuscationConfig(
      applicationPackages = listOf("app"),
      protectionLevel = ProtectionLevel.STRONG,
      renameClasses = true, renameMethods = true, renameFields = true,
      flattenPackages = true, targetPackage = "app",
      controlFlowMode = ControlFlowMode.NONE,
      excludeVirtualization = listOf(".*"), verifyOutput = true)

    for (seed in listOf(0L, 1L, 20261224L, Long.MIN_VALUE)) {
      val output = dir.resolve("inherited-static-$seed.jar")
      val result = Obfuscator(config.copy(seed = seed)).obfuscate(input, output)
      assertTrue(result.classesRenamed > 0 && result.methodsRenamed > 0, "rename must apply seed=$seed")
      val harness = Files.readAllLines(requireNotNull(result.mapping))
        .first { it.startsWith("app/Harness -> ") }.substringAfter(" -> ").replace('/', '.')

      URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { obfuscatedLoader ->
          val left = Workload(originalLoader, "app.Harness")
          val right = Workload(obfuscatedLoader, harness)
          for (scenario in 0..3) for (arg in args)
            assertEquals(left.run(scenario, arg), right.run(scenario, arg),
              "behavior changed: seed=$seed scenario=$scenario arg=$arg")
          assertEquals(listOf("return", "tag:22"), left.run(0, 7))
        }
      }
    }
  }

  private class Workload(loader: ClassLoader, harness: String) {
    private val api = loader.loadClass("contract.Workload")
    private val instance = loader.loadClass(harness).getConstructor().newInstance()
    private val run = api.getMethod("run", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    fun run(scenario: Int, arg: Int): Any = try {
      listOf("return", run.invoke(instance, scenario, arg))
    } catch (e: InvocationTargetException) {
      listOf("throw", e.targetException.javaClass.name, e.targetException.message)
    }
  }
}
