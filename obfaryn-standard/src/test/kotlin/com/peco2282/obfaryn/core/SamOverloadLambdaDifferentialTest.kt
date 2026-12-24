package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path

/**
 * Differential coverage for a lambda whose functional interface declares an abstract SAM AND an
 * overloaded `default` method of the SAME name (different descriptor). The lambda's `invokedynamic`
 * carries only the SAM's name, not its descriptor, so the renamer must map that name to the SAM's
 * new name. Previously the `(owner, name)` set held both overloads' new names, `singleOrNull` returned
 * null, and the lambda reference kept the old name while the interface method was renamed — an
 * `AbstractMethodError` at run time. The fix prefers the SAM-bearing family's name; this pins it.
 */
class SamOverloadLambdaDifferentialTest {
  @TempDir lateinit var dir: Path

  private fun fixture(): Path = JavaJarFixture.compile(dir, mapOf(
    "contract/Workload" to """
      package contract;
      public interface Workload { String run(int scenario, int arg) throws Exception; }
    """.trimIndent(),
    "app/Fn" to """
      package app;
      public interface Fn {
        int apply(int x);                                 // SAM (abstract) -> lambda target
        default int apply(int x, int y) { return apply(x) + y; }  // overload shares the SAM name
      }
    """.trimIndent(),
    "app/Harness" to """
      package app;
      public final class Harness implements contract.Workload {
        public String run(int scenario, int arg) {
          Fn f = x -> x * 2 + arg;        // invokedynamic, dynamic name = "apply", returns app/Fn
          switch (scenario) {
            case 0: return Integer.toString(f.apply(arg));          // SAM call
            case 1: return Integer.toString(f.apply(arg, 7));       // default overload -> calls SAM
            case 2: {
              Fn g = x -> x - arg;
              return f.apply(arg) + ":" + g.apply(arg) + ":" + Integer.toString(f.apply(g.apply(arg), 5));
            }
            default: return f.apply(arg) + "#" + Integer.toString(f.apply(arg, arg));
          }
        }
      }
    """.trimIndent(),
  ))

  private val args = intArrayOf(Int.MIN_VALUE, -97, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE)

  @Test fun lambdaForSamSharingAnOverloadedDefaultNameSurvivesRename() {
    val input = fixture()
    assertTrue(JavaJarFixture.classes(input).any { node ->
      node.methods.any { m -> m.instructions.any { it is InvokeDynamicInsnNode } }
    }, "fixture must compile the lambda to invokedynamic, else the test is vacuous")

    val config = ObfuscationConfig(
      applicationPackages = listOf("app"),
      protectionLevel = ProtectionLevel.STRONG,
      renameClasses = true, renameMethods = true, renameFields = true,
      flattenPackages = true, targetPackage = "app",
      controlFlowMode = ControlFlowMode.NONE,
      excludeVirtualization = listOf(".*"), verifyOutput = true)

    for (seed in listOf(0L, 1L, 20261224L, Long.MIN_VALUE)) {
      val output = dir.resolve("sam-overload-$seed.jar")
      val result = Obfuscator(config.copy(seed = seed)).obfuscate(input, output)
      assertTrue(result.methodsRenamed > 0, "rename must apply seed=$seed")
      val harness = Files.readAllLines(requireNotNull(result.mapping))
        .first { it.startsWith("app/Harness -> ") }.substringAfter(" -> ").replace('/', '.')

      URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { obfuscatedLoader ->
          val left = Workload(originalLoader, "app.Harness")
          val right = Workload(obfuscatedLoader, harness)
          for (scenario in 0..3) for (arg in args)
            assertEquals(left.run(scenario, arg), right.run(scenario, arg),
              "behavior changed: seed=$seed scenario=$scenario arg=$arg")
          assertEquals(listOf("return", "21"), left.run(0, 7))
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
