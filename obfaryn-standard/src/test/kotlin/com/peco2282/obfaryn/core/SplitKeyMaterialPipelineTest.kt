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
 * End-to-end pipeline coverage for `splitKeyMaterial` over a rich, multi-class fixture — the feature
 * was previously exercised only at the unit level ([com.peco2282.obfaryn.core.chain.RandomKeyShardWriter]
 * via RandomKeyShardWriterTest) and at config-mapping level (CLI/Gradle), never through the real
 * [Obfuscator].
 *
 * In OSS the flag only constructs a [com.peco2282.obfaryn.core.chain.RandomKeyShardWriter] and exposes
 * it through `AssemblyContext.keyShards`; no OSS transformer consumes it (only a paid-tier provider
 * does), and merely constructing the writer does not draw from the shared seeded [java.util.Random].
 * Therefore enabling it must be a no-op on the output: the obfuscated artifact must run identically to
 * the original, and must be BYTE-IDENTICAL to the same build with the flag off. This pins that
 * invariant so a future change that accidentally makes the flag perturb OSS output (or the seed
 * stream) is caught. If this ever fails it is a behavior-non-preservation bug candidate, not a test to
 * relax.
 */
class SplitKeyMaterialPipelineTest {
  @TempDir lateinit var dir: Path

  private fun fixture(): Path = JavaJarFixture.compile(dir, mapOf(
    "contract/Workload" to """
      package contract;
      public interface Workload { String run(int scenario, int arg) throws Exception; }
    """.trimIndent(),
    "app/Greeter" to """
      package app;
      final class Greeter {
        static String describe(int arg) {
          String mood = (arg & 1) == 0 ? "calm" : "spark\u0000🌀"; // surrogate + NUL identity
          return "greeter:" + mood + ":" + ("prefix-" + Integer.toHexString(arg) + "-suffix");
        }
      }
    """.trimIndent(),
    "app/Calc" to """
      package app;
      final class Calc {
        static String fold(int arg) {
          long acc = 1125899906842597L;
          for (int i = 0; i < 8; i++) acc = acc * 31 + (arg ^ (i * 2654435761L));
          int wrapped = (int) acc * 7 - 13;
          long shifted = ((long) arg << 20) | (acc >>> 7);
          return acc + ":" + wrapped + ":" + shifted;
        }
      }
    """.trimIndent(),
    "app/Catalog" to """
      package app;
      final class Catalog {
        private static final String[] ITEMS = { "alpha", "beta", "gamma", "delta", "epsilon" };
        static String pick(int arg) {
          int i = Math.floorMod(arg, ITEMS.length);
          switch (i) {
            case 0: return "first:" + ITEMS[0];
            case 2: return "third:" + ITEMS[2] + ITEMS[4];
            default: return "other:" + ITEMS[i] + ":" + i;
          }
        }
      }
    """.trimIndent(),
    "app/Harness" to """
      package app;
      public final class Harness implements contract.Workload {
        public String run(int scenario, int arg) {
          switch (scenario) {
            case 0: return Greeter.describe(arg);
            case 1: return Calc.fold(arg);
            case 2: return Catalog.pick(arg);
            default: return Greeter.describe(arg) + "|" + Calc.fold(arg) + "|" + Catalog.pick(arg);
          }
        }
      }
    """.trimIndent(),
  ))

  private val args = intArrayOf(Int.MIN_VALUE, -97, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE)

  private fun assertRunsLikeOriginal(input: Path, output: Path, harnessName: String) {
    URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
      URLClassLoader(arrayOf(output.toUri().toURL()), null).use { obfuscatedLoader ->
        val left = Workload(originalLoader, "app.Harness")
        val right = Workload(obfuscatedLoader, harnessName)
        for (scenario in 0..3) for (arg in args)
          assertEquals(left.run(scenario, arg), right.run(scenario, arg),
            "split-on output diverged from original: scenario=$scenario arg=$arg")
      }
    }
  }

  @Test fun splitKeyMaterialIsByteIdenticalAndBehaviorPreservingUnderStandardProfile() {
    val input = fixture()
    fun base(seed: Long) = ObfuscationConfig(
      stringEncryption = true, numberObfuscation = true,
      renameClasses = false, renameMethods = false, renameFields = false,
      seed = seed, verifyOutput = true)
    for (seed in listOf(0L, 1L, 20261213L, Long.MIN_VALUE)) {
      val off = dir.resolve("std-off-$seed.jar")
      val on = dir.resolve("std-on-$seed.jar")
      Obfuscator(base(seed).copy(splitKeyMaterial = false)).obfuscate(input, off)
      Obfuscator(base(seed).copy(splitKeyMaterial = true)).obfuscate(input, on)
      assertArrayEquals(Files.readAllBytes(off), Files.readAllBytes(on)) {
        "splitKeyMaterial perturbed OSS output (no consumer exists) at seed=$seed"
      }
      assertRunsLikeOriginal(input, on, "app.Harness")
    }
  }

  @Test fun splitKeyMaterialIsByteIdenticalUnderStrongProfile() {
    val input = fixture()
    fun strong(seed: Long) = ObfuscationConfig(
      applicationPackages = listOf("app"),
      protectionLevel = ProtectionLevel.STRONG,
      stringEncryption = true, numberObfuscation = true,
      renameClasses = true, renameMethods = true, renameFields = true,
      flattenPackages = true, targetPackage = "app", stripGenericSignatures = true,
      integerArithmetic = true, maxArithmeticOperationsPerMethod = 4,
      controlFlowMode = ControlFlowMode.LIGHT, callIndirection = true, prelinkCalls = true,
      excludeVirtualization = listOf(".*"), verifyOutput = true, seed = seed,
      transformationBudget = TransformationBudget(10000, 256, 1024, 300, 60000))
    for (seed in listOf(0L, 7L, Long.MIN_VALUE)) {
      val off = dir.resolve("strong-off-$seed.jar")
      val on = dir.resolve("strong-on-$seed.jar")
      Obfuscator(strong(seed).copy(splitKeyMaterial = false)).obfuscate(input, off)
      val result = Obfuscator(strong(seed).copy(splitKeyMaterial = true)).obfuscate(input, on)
      assertArrayEquals(Files.readAllBytes(off), Files.readAllBytes(on)) {
        "splitKeyMaterial perturbed STRONG output (no consumer exists) at seed=$seed"
      }
      // contract.* stays outside applicationPackages, so the interface keeps its name; app.Harness
      // is renamed and resolved through the mapping, as the other stateful differential fixtures do.
      val harness = Files.readAllLines(requireNotNull(result.mapping))
        .first { it.startsWith("app/Harness -> ") }.substringAfter(" -> ").replace('/', '.')
      assertRunsLikeOriginal(input, on, harness)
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
