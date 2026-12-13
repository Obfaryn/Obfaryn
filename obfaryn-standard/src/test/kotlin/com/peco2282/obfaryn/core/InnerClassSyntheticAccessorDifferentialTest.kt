package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.protection.TransformationBudget
import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path

/**
 * Differential coverage for the SYNTHETIC members javac emits around nested classes: a non-static
 * inner class's `this$0` outer reference and the `access$NNN` accessor methods generated when it
 * reads/writes a private field or calls a private method of the enclosing class, plus an anonymous
 * class capturing `this` and a local. These synthetic members and their call sites must be renamed
 * consistently and their bodies transformed without breaking the outer/inner link — a classic
 * renaming-obfuscator hazard with no prior end-to-end differential.
 *
 * Run under the full STRONG profile; original vs obfuscated compared over a scenario/arg grid. A
 * divergence is a behavior-non-preservation bug candidate, not a test to relax.
 */
class InnerClassSyntheticAccessorDifferentialTest {
  @TempDir lateinit var dir: Path

  private fun fixture(): Path = JavaJarFixture.compile(dir, mapOf(
    "contract/Workload" to """
      package contract;
      public interface Workload { String run(int scenario, int arg) throws Exception; }
    """.trimIndent(),
    "app/Outer" to """
      package app;
      public class Outer {
        private int secret;
        private final String label;
        Outer(int s) { secret = s; label = "L" + s; }
        private String whisper() { return "sh:" + secret + ":" + label; }   // private -> access${'$'} from Inner
        class Inner {                                                        // non-static -> this${'$'}0
          int boost(int k) { secret += k; return secret; }                  // writes private outer field
          String tell() { return whisper() + ":" + boost(1); }              // calls private outer method
        }
        static class Holder {                                               // static nested
          final int v; Holder(int v) { this.v = v; }
          int doubled() { return v * 2; }
        }
        String compute(int k) {
          Inner i = new Inner();
          String a = i.tell();
          int b = i.boost(k);
          final Holder h = new Holder(k);
          final int localCap = k ^ 0x55;
          Runnable r = new Runnable() {                                     // anonymous: captures this + locals
            public void run() { secret += localCap + h.doubled(); }
          };
          r.run();
          return a + "|" + b + "|" + h.doubled() + "|" + secret;
        }
      }
    """.trimIndent(),
    "app/Harness" to """
      package app;
      public final class Harness implements contract.Workload {
        public String run(int scenario, int arg) {
          switch (scenario) {
            case 0: return new Outer(arg).compute(arg);
            case 1: return new Outer(arg).compute(1) + "#" + new Outer(-arg).compute(arg);
            default: return new Outer(arg).compute(arg) + "#" + new Outer(arg).compute(arg);
          }
        }
      }
    """.trimIndent(),
  ))

  private val args = intArrayOf(Int.MIN_VALUE, -97, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE)

  @Test fun innerClassSyntheticAccessorsArePreservedUnderStrong() {
    val input = fixture()
    val config = ObfuscationConfig(
      applicationPackages = listOf("app"),
      protectionLevel = ProtectionLevel.STRONG,
      stringEncryption = true, numberObfuscation = true,
      renameClasses = true, renameMethods = true, renameFields = true,
      flattenPackages = true, targetPackage = "app", stripGenericSignatures = true,
      integerArithmetic = true, maxArithmeticOperationsPerMethod = 4,
      controlFlowMode = ControlFlowMode.LIGHT, callIndirection = true, prelinkCalls = true,
      excludeVirtualization = listOf(".*"), verifyOutput = true,
      transformationBudget = TransformationBudget(10000, 256, 1024, 300, 60000))

    for (seed in listOf(0L, 1L, 20261213L, Long.MIN_VALUE)) {
      val output = dir.resolve("inner-$seed.jar")
      val result = Obfuscator(config.copy(seed = seed)).obfuscate(input, output)
      assertTrue(result.classesRenamed > 0 && result.methodsRenamed > 0, "rename must apply seed=$seed")
      val harness = Files.readAllLines(requireNotNull(result.mapping))
        .first { it.startsWith("app/Harness -> ") }.substringAfter(" -> ").replace('/', '.')

      URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { obfuscatedLoader ->
          val left = Workload(originalLoader, "app.Harness")
          val right = Workload(obfuscatedLoader, harness)
          for (scenario in 0..2) for (arg in args)
            assertEquals(left.run(scenario, arg), right.run(scenario, arg),
              "behavior changed: seed=$seed scenario=$scenario arg=$arg")
          // Independent oracle: exact synthetic-accessor interplay for a fixed input.
          assertEquals(listOf("return", "sh:0:L0:1|1|0|86"), left.run(0, 0))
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
