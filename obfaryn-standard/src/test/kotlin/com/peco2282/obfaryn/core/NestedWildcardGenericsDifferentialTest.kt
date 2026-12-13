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
 * Differential coverage for nested and wildcard generics under `stripGenericSignatures = true`. The
 * existing GenericsBridge fixture covers only single-level erasure and covariant-return bridges; this
 * exercises bounded wildcards (`? extends`, `? super`), nested type arguments
 * (`Map<String, List<? extends Number>>`, `Map<String, Map<String, Integer>>`) and a bounded generic
 * method (`<T extends Comparable<? super T>>`). Those shapes make `javac` emit extra `checkcast`s at
 * every erased boundary and a `Signature` attribute on each member; stripping the signature must not
 * perturb the erased runtime path, and rename / call-indirection / control-flow must preserve the
 * checkcast-heavy code. Run under the full STRONG profile across seeds; the generic erasure means the
 * observable behaviour is pure value computation, compared against the original.
 */
class NestedWildcardGenericsDifferentialTest {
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

  @Test fun nestedAndWildcardGenericsArePreservedUnderStrippedSignatures() {
    val input = compileAndPackage(
      sources = mapOf(
        "contract/Workload" to """
          package contract;
          public interface Workload { String run(int scenario, int arg) throws Throwable; }
        """.trimIndent(),
        "app/Generics" to """
          package app;
          import java.util.*;
          public final class Generics {
            // nested type args + bounded wildcard producer
            static double sumAll(Map<String, List<? extends Number>> m) {
              double s = 0;
              for (Map.Entry<String, List<? extends Number>> e : m.entrySet())
                for (Number n : e.getValue()) s += n.doubleValue();
              return s;
            }
            // bounded wildcard consumer (? super)
            static void fill(List<? super Integer> sink, int n) { for (int i = 0; i < n; i++) sink.add(i); }
            // bounded generic method
            static <T extends Comparable<? super T>> T maxOf(List<? extends T> xs) {
              T best = xs.get(0);
              for (T x : xs) if (x.compareTo(best) > 0) best = x;
              return best;
            }
            static int nestedMapLookup(Map<String, Map<String, Integer>> m, String a, String b) {
              Map<String, Integer> inner = m.getOrDefault(a, Collections.emptyMap());
              return inner.getOrDefault(b, -1);
            }
          }
        """.trimIndent(),
        "app/Harness" to """
          package app;
          import java.util.*;
          public final class Harness implements contract.Workload {
            public String run(int scenario, int arg) throws Throwable {
              int k = Math.floorMod(arg, 5) + 1;
              switch (scenario) {
                case 0: {
                  Map<String, List<? extends Number>> m = new LinkedHashMap<>();
                  m.put("ints", Arrays.asList(1, 2, k));
                  m.put("longs", Arrays.asList(10L, (long) arg));
                  m.put("doubles", Arrays.asList(0.5, k * 1.5));
                  return "sum=" + Generics.sumAll(m);
                }
                case 1: {
                  List<Number> sink = new ArrayList<>();
                  Generics.fill(sink, k);
                  return "filled=" + sink;
                }
                case 2: {
                  List<Integer> xs = Arrays.asList(arg, k, -k, arg / 2, 0);
                  List<String> ss = Arrays.asList("b", "a" + k, "zz", "m");
                  return "maxI=" + Generics.maxOf(xs) + ",maxS=" + Generics.maxOf(ss);
                }
                case 3: {
                  Map<String, Map<String, Integer>> m = new HashMap<>();
                  Map<String, Integer> inner = new HashMap<>();
                  inner.put("x", k); inner.put("y", arg);
                  m.put("g", inner);
                  return "nl=" + Generics.nestedMapLookup(m, "g", (arg % 2 == 0) ? "x" : "y")
                       + "," + Generics.nestedMapLookup(m, "absent", "x");
                }
                default: throw new UnsupportedOperationException("scenario");
              }
            }
          }
        """.trimIndent(),
      ),
    )

    val config = ObfuscationConfig(
      applicationPackages = listOf("app"),
      protectionLevel = ProtectionLevel.STRONG,
      stringEncryption = true, numberObfuscation = true,
      renameClasses = true, renameMethods = true, renameFields = true,
      flattenPackages = true, targetPackage = "app", stripGenericSignatures = true,
      integerArithmetic = true, maxArithmeticOperationsPerMethod = 4,
      controlFlowMode = ControlFlowMode.LIGHT, callIndirection = true, prelinkCalls = true,
      excludeVirtualization = listOf(".*"), verifyOutput = true,
      transformationBudget = TransformationBudget(10000, 256, 1024, 300, 60000),
    )

    for (seed in listOf(0L, 1L, 20261214L, Long.MIN_VALUE)) {
      val output = dir.resolve("gen-$seed.jar")
      val result = Obfuscator(config.copy(seed = seed)).obfuscate(input, output)
      assertTrue(result.classesRenamed > 0 && result.methodsRenamed > 0, "rename pass must apply for seed=$seed")

      val mappedHarness = Files.readAllLines(requireNotNull(result.mapping))
        .first { it.startsWith("app/Harness -> ") }.substringAfter(" -> ").replace('/', '.')

      URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { transformedLoader ->
          val left = Workload(originalLoader, "app.Harness")
          val right = Workload(transformedLoader, mappedHarness)
          for (arg in intArrayOf(Int.MIN_VALUE, -97, -4, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE))
            for (scenario in 0..3)
              assertEquals(left.run(scenario, arg), right.run(scenario, arg), "seed=$seed scenario=$scenario arg=$arg")

          assertEquals(left.run(2, 7), right.run(2, 7))
          assertEquals(listOf("return", "nl=3,-1"), left.run(3, 2)) // inner "x"=k=3; absent -> -1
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
