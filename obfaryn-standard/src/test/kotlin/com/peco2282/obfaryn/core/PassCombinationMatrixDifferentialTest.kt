package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.protection.TransformationBudget
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * Behaviour-preservation + verifier-validity across PAIRWISE combinations of the individual OSS
 * passes, plus an all-on configuration. The existing suite covers each pass alone (StatefulDifferential)
 * and one fixed STRONG profile, but never the interaction of two independent passes -- where a bug that
 * only appears when pass A rewrites a region pass B later depends on (e.g. call-indirection over
 * control-flow-reordered blocks, integer-arithmetic over string-decrypt scaffolding, rename over
 * flattened packages) would hide. Each combination obfuscates the same input with `verifyOutput=true`
 * (so a bad frame/maxStack fails fast) and executes original vs obfuscated over a scenario/arg grid.
 *
 * The fixture is compiled once and reused; passes are toggled on a STANDARD base (all passes off) so
 * each combination isolates exactly the two passes under test. `flattenPackages` and
 * `stripGenericSignatures`, which only ever rode along inside the all-on STRONG profiles before, are
 * first-class toggles here. An application scope is always set so the scope-gated passes are legal.
 */
class PassCombinationMatrixDifferentialTest {
  @TempDir lateinit var dir: Path

  private fun compileAndPackage(sources: Map<String, String>): Path {
    val files = sources.map { (name, source) ->
      dir.resolve("sources/$name.java").also { Files.createDirectories(it.parent); Files.write(it, source.toByteArray()) }
    }
    val classes = dir.resolve("classes"); Files.createDirectories(classes)
    val diagnostics = ByteArrayOutputStream()
    val args = listOf("--release", "21", "-d", classes.toString()) + files.map(Path::toString)
    val exit = ToolProvider.getSystemJavaCompiler().run(null, ByteArrayOutputStream(), diagnostics, *args.toTypedArray())
    assertEquals(0, exit, diagnostics.toString())
    val input = dir.resolve("input.jar")
    JarOutputStream(Files.newOutputStream(input)).use { jar ->
      Files.walk(classes).use { paths ->
        paths.filter { it.toString().endsWith(".class") }.sorted().forEach {
          jar.putNextEntry(JarEntry(classes.relativize(it).toString().replace('\\', '/')))
          jar.write(Files.readAllBytes(it)); jar.closeEntry()
        }
      }
    }
    return input
  }

  private data class Toggle(val name: String, val apply: (ObfuscationConfig) -> ObfuscationConfig)

  @Test fun pairwisePassCombinationsPreserveBehaviorAndVerify() {
    val input = compileAndPackage(
      sources = mapOf(
        "contract/Workload" to """
          package contract;
          public interface Workload { String run(int scenario, int arg) throws Throwable; }
        """.trimIndent(),
        "app/util/Helper" to """
          package app.util;
          public final class Helper {
            public static long mix(int a, int b) {
              long acc = 0x9E3779B97F4A7C15L;
              for (int i = 0; i < 5; i++) { acc = (acc * 31) + a; acc ^= (acc >>> 17); acc += b; }
              return acc;
            }
            public static <T> T identity(T t) { return t; }
          }
        """.trimIndent(),
        "app/Box" to """
          package app;
          public final class Box<T> {
            private T value;
            public void put(T v) { this.value = v; }
            public T get() { return value; }
          }
        """.trimIndent(),
        "app/Op" to """
          package app;
          public enum Op { ADD, SUB, MUL; }
        """.trimIndent(),
        "app/Harness" to """
          package app;
          import app.util.Helper;
          public final class Harness implements contract.Workload {
            static int apply(Op op, int a, int b) {
              switch (op) { case ADD: return a + b; case SUB: return a - b; default: return a * b; }
            }
            public String run(int scenario, int arg) throws Throwable {
              switch (scenario) {
                case 0: { // arithmetic + loop + branch
                  long m = Helper.mix(arg, Math.floorMod(arg, 7));
                  int r = (arg % 2 == 0) ? apply(Op.ADD, arg, 3) : apply(Op.MUL, arg, 2);
                  return m + ":" + r + ":" + apply(Op.values()[Math.floorMod(arg, 3)], arg, 4);
                }
                case 1: { // strings + enum switch
                  StringBuilder sb = new StringBuilder("v=");
                  for (Op op : Op.values()) sb.append(op.name()).append(apply(op, arg, 2)).append(',');
                  return sb.toString();
                }
                case 2: { // generics across packages
                  Box<String> b = new Box<>();
                  b.put(Helper.identity("k" + Math.floorMod(arg, 5)));
                  return b.get() + ":" + (arg < 0 ? "neg" : "pos");
                }
                default: throw new UnsupportedOperationException("scenario");
              }
            }
          }
        """.trimIndent(),
      ),
    )

    val base = ObfuscationConfig(
      applicationPackages = listOf("app"),
      protectionLevel = ProtectionLevel.STANDARD,
      controlFlowMode = ControlFlowMode.NONE,
      excludeVirtualization = listOf(".*"),
      verifyOutput = true,
      transformationBudget = TransformationBudget(10000, 256, 1024, 300, 60000),
    )
    val toggles = listOf(
      Toggle("strings") { it.copy(stringEncryption = true) },
      Toggle("numbers") { it.copy(numberObfuscation = true) },
      Toggle("rename") { it.copy(renameClasses = true, renameMethods = true, renameFields = true) },
      Toggle("flow") { it.copy(controlFlowMode = ControlFlowMode.LIGHT) },
      Toggle("intarith") { it.copy(integerArithmetic = true, maxArithmeticOperationsPerMethod = 4) },
      Toggle("calls") { it.copy(callIndirection = true) },
      Toggle("prelink") { it.copy(prelinkCalls = true, callIndirection = true) }, // prelink requires call indirection
      Toggle("flatten") { it.copy(flattenPackages = true, targetPackage = "app") },
      Toggle("stripsig") { it.copy(stripGenericSignatures = true) },
    )

    // All unordered pairs, plus the all-on config, each at a deterministic seed.
    data class Combo(val label: String, val config: ObfuscationConfig)
    val combos = ArrayList<Combo>()
    for (i in toggles.indices) for (j in i + 1 until toggles.size) {
      combos.add(Combo("${toggles[i].name}+${toggles[j].name}", toggles[j].apply(toggles[i].apply(base))))
    }
    combos.add(Combo("all-on", toggles.fold(base) { c, t -> t.apply(c) }))

    val args = intArrayOf(Int.MIN_VALUE, -97, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE)
    val original = URLClassLoader(arrayOf(input.toUri().toURL()), null)
    val left = Workload(original, "app.Harness")
    try {
      combos.forEachIndexed { index, combo ->
        val seed = 20261214L + index
        val output = dir.resolve("combo-$index.jar")
        val result = Obfuscator(combo.config.copy(seed = seed)).obfuscate(input, output)
        // rename AND flatten relocate app/Harness and record it in the mapping; resolve from the
        // mapping whenever one exists so the dispatcher is found under its final name.
        val harness = result.mapping?.let { m ->
          Files.readAllLines(m).firstOrNull { it.startsWith("app/Harness -> ") }
            ?.substringAfter(" -> ")?.replace('/', '.')
        } ?: "app.Harness"
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { obf ->
          val right = Workload(obf, harness)
          for (arg in args) for (scenario in 0..2) {
            assertEquals(left.run(scenario, arg), right.run(scenario, arg)) {
              "behavior changed: combo=${combo.label} seed=$seed scenario=$scenario arg=$arg"
            }
          }
        }
      }
    } finally {
      original.close()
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
