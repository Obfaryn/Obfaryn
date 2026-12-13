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
 * Differential coverage for language constructs the suite did not exercise end-to-end: synthetic
 * BRIDGE methods (generic erasure bridges and covariant-return bridges), LOCAL classes capturing
 * enclosing state, and MULTI-CATCH. Bridge methods are a classic correctness hazard for a renaming
 * obfuscator — a bridge and the method it forwards to must be renamed consistently, and generic
 * signatures are stripped here, so dispatch has to survive on the erased members alone.
 *
 * Run under the full STRONG profile (rename + flatten + string/number + int-arith + LIGHT control
 * flow + call indirection/prelink), original vs obfuscated compared over a scenario/arg grid. A
 * divergence is a behavior-non-preservation bug candidate, not a test to relax.
 */
class GenericsBridgeAndLanguageEdgeDifferentialTest {
  @TempDir lateinit var dir: Path

  private fun fixture(): Path = JavaJarFixture.compile(dir, mapOf(
    "contract/Workload" to """
      package contract;
      public interface Workload { String run(int scenario, int arg) throws Exception; }
    """.trimIndent(),
    // Generic interface -> erasure bridges get()/put(Object) in the implementor.
    "app/Box" to """
      package app;
      interface Box<T> { T get(); void put(T v); }
    """.trimIndent(),
    "app/StrBox" to """
      package app;
      final class StrBox implements Box<String> {
        private String v = "empty";
        public String get() { return v; }
        public void put(String v) { this.v = "<" + v + ">"; }
      }
    """.trimIndent(),
    // Covariant return -> Cat gets a synthetic bridge Animal reproduce().
    "app/Animal" to """
      package app;
      class Animal { Animal reproduce() { return new Animal(); } String kind() { return "animal"; } }
    """.trimIndent(),
    "app/Cat" to """
      package app;
      final class Cat extends Animal { Cat reproduce() { return new Cat(); } String kind() { return "cat"; } }
    """.trimIndent(),
    // Comparable<T> -> bridge compareTo(Object).
    "app/Ver" to """
      package app;
      final class Ver implements Comparable<Ver> {
        final int n; Ver(int n) { this.n = n; }
        public int compareTo(Ver o) { return Integer.compare(n, o.n); }
        public String toString() { return "v" + n; }
      }
    """.trimIndent(),
    "app/Edge" to """
      package app;
      import java.util.ArrayList;
      import java.util.Collections;
      import java.util.List;
      final class Edge {
        @SuppressWarnings({"unchecked","rawtypes"})
        static String bridges(int arg) {
          Box raw = new StrBox();          // raw type -> calls bridge put(Object)/get()
          raw.put("k" + arg);
          Object got = raw.get();           // bridge get()
          Animal a = new Cat();
          Animal baby = a.reproduce();      // bridge Animal reproduce() on Cat
          List<Ver> vs = new ArrayList<Ver>();
          vs.add(new Ver(arg)); vs.add(new Ver(-arg)); vs.add(new Ver(arg ^ 7));
          Collections.sort(vs);             // uses compareTo(Object) bridge
          return got + ":" + baby.kind() + ":" + a.kind() + ":" + vs;
        }
        static String local(int arg) {
          final int base = arg;             // captured by the local class
          class Counter {
            final int step;
            Counter(int s) { step = s; }
            int at(int i) { return base + step * i - arg; }
          }
          Counter c = new Counter(arg % 5);
          long sum = 0;
          for (int i = 0; i < 4; i++) sum += c.at(i);
          return "local:" + sum;
        }
        static String multi(int arg) {
          try {
            if (Math.floorMod(arg, 3) == 0) { int z = arg - arg; return "div:" + (arg / z); }
            else if (Math.floorMod(arg, 3) == 1) { return "parse:" + Integer.parseInt("NaN" + arg); }
            else { return "ok:" + (arg * 2L); }
          } catch (ArithmeticException | NumberFormatException e) {
            return "caught:" + e.getClass().getSimpleName();
          }
        }
      }
    """.trimIndent(),
    "app/Harness" to """
      package app;
      public final class Harness implements contract.Workload {
        public String run(int scenario, int arg) {
          switch (scenario) {
            case 0: return Edge.bridges(arg);
            case 1: return Edge.local(arg);
            case 2: return Edge.multi(arg);
            default: return Edge.bridges(arg) + "|" + Edge.local(arg) + "|" + Edge.multi(arg);
          }
        }
      }
    """.trimIndent(),
  ))

  private val args = intArrayOf(Int.MIN_VALUE, -97, -3, -1, 0, 1, 2, 3, 7, 42, 1000, Int.MAX_VALUE)

  @Test fun bridgeMethodsLocalClassesAndMultiCatchArePreservedUnderStrong() {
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
      val output = dir.resolve("edge-$seed.jar")
      val result = Obfuscator(config.copy(seed = seed)).obfuscate(input, output)
      assertEquals(0, result.methodsVirtualized, "no virtualization expected")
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
          // Independent oracles at fixed args (erased-member dispatch must be exact).
          assertEquals(listOf("return", "<k0>:cat:cat:[v0, v0, v7]"), left.run(0, 0))
          assertEquals(listOf("return", "caught:ArithmeticException"), left.run(2, 0))
          assertEquals(listOf("return", "caught:NumberFormatException"), left.run(2, 1))
          assertEquals(listOf("return", "ok:4"), left.run(2, 2))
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
