package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.protection.TransformationBudget
import com.peco2282.obfaryn.core.support.ObfuscationHarness
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Drives boundary-shaped constructs through the full pipeline with output verification on, via the
 * shared [ObfuscationHarness]: interface `default`/`static` methods (interface-owner handling in
 * rename / call-indirection), string literals including unicode and an unpaired UTF-16 surrogate,
 * numeric edge values, and an array/loop body (stack-map frame recomputation). These are exactly
 * the shapes whose mishandling produces bytecode that compiles and passes a unit assertion but
 * fails JVM verification or changes behavior at runtime.
 */
class BoundaryShapesDifferentialTest {
  @TempDir lateinit var dir: Path

  private val fixture = ObfuscationHarness.Fixture(
    scenarios = listOf(0, 1, 2, 3, 4),
    sources = mapOf(
      "contract/Workload" to """
        package contract;
        public interface Workload { Object run(int scenario, int arg); }
      """.trimIndent(),
      // Interface with a default AND a static method: both get renamed and body-transformed, so
      // the engine must emit interface-legal bytecode and interface-kind invocations.
      "app/Shape" to """
        package app;
        public interface Shape {
          int base(int arg);
          default String describe(int arg) { return "shape:" + (base(arg) * 31 + 7) + ":日本😀"; }
          static int staticCompute(int arg) { return (arg ^ 0x5A5A5A5A) + 1; }
        }
      """.trimIndent(),
      "app/ShapeImpl" to """
        package app;
        public final class ShapeImpl implements Shape {
          public int base(int arg) { return arg < 0 ? -arg : arg; }
        }
      """.trimIndent(),
      "app/Harness" to """
        package app;
        public final class Harness implements contract.Workload {
          public Object run(int scenario, int arg) {
            switch (scenario) {
              case 0: return new ShapeImpl().describe(arg);
              case 1: return Integer.valueOf(Shape.staticCompute(arg));
              case 2: {
                String base = "α日本😀" + ((arg & 1) == 0 ? "-even" : "-odd");
                String lone = "lone\uD83Dtail"; // unpaired high surrogate
                return base + "/" + lone + "/" + lone.length();
              }
              case 3: {
                long v = (long) Integer.MIN_VALUE + arg;
                int w = (int) (v * 1000003L) ^ 0x7FFFFFFF;
                return Integer.valueOf(w + Integer.MAX_VALUE);
              }
              case 4: {
                int n = (arg & 7) + 1;
                int[] a = new int[n];
                int sum = 0;
                for (int i = 0; i < n; i++) { a[i] = (i * arg) ^ (i + 13); sum += a[i]; }
                return Integer.valueOf(sum);
              }
              default: throw new UnsupportedOperationException("scenario " + scenario);
            }
          }
        }
      """.trimIndent(),
    ),
  )

  private fun strong(cf: ControlFlowMode) = ObfuscationConfig(
    applicationPackages = listOf("app"),
    protectionLevel = ProtectionLevel.STRONG,
    stringEncryption = true, numberObfuscation = true,
    renameClasses = true, renameMethods = true, renameFields = true,
    flattenPackages = true, targetPackage = "app", stripGenericSignatures = true,
    integerArithmetic = true, maxArithmeticOperationsPerMethod = 4,
    controlFlowMode = cf, callIndirection = true, prelinkCalls = true,
    excludeVirtualization = listOf(".*"),
    transformationBudget = TransformationBudget(10000, 256, 1024, 300, 60000),
  )

  @Test fun `boundary shapes survive the strong pipeline (light control flow)`() {
    ObfuscationHarness.assertBehaviorPreserved(dir, fixture, strong(ControlFlowMode.LIGHT))
  }

  @Test fun `boundary shapes survive the strong pipeline (dispatch control flow)`() {
    ObfuscationHarness.assertBehaviorPreserved(dir, fixture, strong(ControlFlowMode.DISPATCH))
  }
}
