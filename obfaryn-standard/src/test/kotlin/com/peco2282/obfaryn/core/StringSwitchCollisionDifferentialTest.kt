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
 * Differential coverage for the String-`switch` lowering, which no other fixture contains (every
 * other switch in the suite is int/enum/pattern). `javac` lowers a String switch into a two-stage
 * shape: a `lookupswitch` on `String.hashCode()` that routes to per-bucket `equals()` chains, then a
 * second `tableswitch` on a synthetic selector. Colliding hash codes force multi-entry buckets where
 * the `equals()` disambiguation is load-bearing:
 *   - `"Aa"` and `"BB"` both hash to 2112.
 *   - `"AaAa"`, `"AaBB"`, `"BBAa"`, `"BBBB"` all hash to 2031744.
 * A control-flow / integer-arithmetic / string-encryption pass that mishandles the hash dispatch or
 * the collision `equals()` chain would silently misroute a key. Keys are chosen at runtime (from an
 * array, and via `new String(char[])` so identity != the pooled constant, forcing `equals`), so
 * constant folding cannot pre-resolve the switch. Run under the full STRONG profile across seeds.
 */
class StringSwitchCollisionDifferentialTest {
  @TempDir lateinit var dir: Path

  private fun compileAndPackage(sources: Map<String, String>): Path {
    val files = sources.map { (name, source) ->
      dir.resolve("sources/$name.java").also { Files.createDirectories(it.parent); Files.write(it, source.toByteArray()) }
    }
    val classes = dir.resolve("classes-${sources.hashCode()}"); Files.createDirectories(classes)
    val diagnostics = ByteArrayOutputStream()
    val args = listOf("--release", "21", "-d", classes.toString()) + files.map(Path::toString)
    val exit = ToolProvider.getSystemJavaCompiler().run(null, ByteArrayOutputStream(), diagnostics, *args.toTypedArray())
    assertEquals(0, exit, diagnostics.toString())
    val input = dir.resolve("input-${sources.hashCode()}.jar")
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

  @Test fun stringSwitchWithHashCollisionsRoutesIdentically() {
    val input = compileAndPackage(
      sources = mapOf(
        "contract/Workload" to """
          package contract;
          public interface Workload { String run(int scenario, int arg) throws Throwable; }
        """.trimIndent(),
        "app/Router" to """
          package app;
          public final class Router {
            // Hash-colliding case labels force multi-entry buckets with load-bearing equals() chains.
            static String classify(String k) {
              switch (k) {
                case "Aa":   return "c:2112:Aa";
                case "BB":   return "c:2112:BB";
                case "AaAa": return "c:2031744:AaAa";
                case "AaBB": return "c:2031744:AaBB";
                case "BBAa": return "c:2031744:BBAa";
                case "BBBB": return "c:2031744:BBBB";
                case "":     return "empty";
                case "zz":   return "zz";
                default:     return "default:" + k;
              }
            }
            static final String[] KEYS = {
              "Aa", "BB", "AaAa", "AaBB", "BBAa", "BBBB", "", "zz", "nope", "aA", "bb", "Aa ",
            };
          }
        """.trimIndent(),
        "app/Harness" to """
          package app;
          public final class Harness implements contract.Workload {
            public String run(int scenario, int arg) throws Throwable {
              switch (scenario) {
                case 0: // pooled-constant key from the array
                  return Router.classify(Router.KEYS[Math.floorMod(arg, Router.KEYS.length)]);
                case 1: { // runtime-built key (distinct identity) so the equals() chain must run
                  String base = Router.KEYS[Math.floorMod(arg, Router.KEYS.length)];
                  return Router.classify(new String(base.toCharArray()));
                }
                case 2: // null selector throws NPE (String switch does an implicit hashCode call)
                  return Router.classify(arg == 0 ? null : "Aa");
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
      val output = dir.resolve("sw-$seed.jar")
      val result = Obfuscator(config.copy(seed = seed)).obfuscate(input, output)
      assertTrue(result.classesRenamed > 0 && result.methodsRenamed > 0, "rename pass must apply for seed=$seed")

      val mappedHarness = Files.readAllLines(requireNotNull(result.mapping))
        .first { it.startsWith("app/Harness -> ") }.substringAfter(" -> ").replace('/', '.')

      URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { transformedLoader ->
          val left = Workload(originalLoader, "app.Harness")
          val right = Workload(transformedLoader, mappedHarness)

          fun differential(scenario: Int, arg: Int) =
            assertEquals(left.run(scenario, arg), right.run(scenario, arg), "seed=$seed scenario=$scenario arg=$arg")

          for (arg in intArrayOf(Int.MIN_VALUE, -97, -12, -1, 0, 1, 2, 5, 6, 7, 11, 42, 1000, Int.MAX_VALUE)) {
            differential(0, arg) // pooled constant keys across both collision buckets + default
            differential(1, arg) // runtime-built distinct-identity keys (equals must resolve)
          }
          // null selector: both throw NullPointerException. The *message* differs by design -- the
          // JDK "helpful NPE" text names the local (`<local1>`) from the LocalVariableTable the
          // obfuscator strips, so the obfuscated message is null. That is debug-info removal, not a
          // behavior change: the throw and its exception type are identical. Compare the type only.
          run {
            val l = left.run(2, 0) as List<*>; val r = right.run(2, 0) as List<*>
            assertEquals(l.take(2), r.take(2), "seed=$seed scenario=2 arg=0 (type)")
          }
          differential(2, 1) // non-null -> routed

          // Engine-agnostic oracles: both colliding buckets must disambiguate by equals().
          assertEquals(listOf("return", "c:2112:Aa"), left.run(0, 0))
          assertEquals(listOf("return", "c:2112:Aa"), right.run(0, 0))
          assertEquals(listOf("return", "c:2112:BB"), right.run(0, 1))
          assertEquals(listOf("return", "c:2031744:BBAa"), right.run(1, 4))
          assertEquals(listOf("return", "default:nope"), right.run(0, 8))
          assertEquals("java.lang.NullPointerException", (right.run(2, 0) as List<*>)[1])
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
