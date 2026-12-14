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
 * Differential coverage for `record` runtime semantics under the *full* STRONG pipeline, as an
 * execute-and-compare. `RecordAndValueClassRenamingTest` already covers component reflection and
 * `ObjectMethods` under a rename-only pass; this adds the parts that pass leaves untested:
 *
 *  - The auto-generated `equals`/`hashCode`/`toString` are backed by an `invokedynamic` to
 *    `java.lang.runtime.ObjectMethods.bootstrap`, whose static arguments carry the record class, a
 *    `\u0001`-separated list of component *names*, and a `MethodHandle` per component accessor. The
 *    full pipeline (strings + numbers + flatten + integer arithmetic + light control flow + call
 *    indirection + prelink) must leave that bootstrap and its handles intact, or `equals`/`hashCode`
 *    silently disagree and `toString` loses or reorders components.
 *  - The *compact constructor* (validation that throws + field normalization) must run on canonical
 *    construction exactly as before transformation.
 *
 * `toString`'s leading simple-name differs by construction once the class is renamed, so only the
 * bracketed component portion (`[x=.., y=..]`, whose component names records keep reflectively) is
 * compared. Everything runs inside the artifact; `contract.*` is kept and `app.Harness` resolved via
 * the mapping; several seeds.
 */
class RecordSemanticsDifferentialTest {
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

  @Test fun recordObjectMethodsAndCompactConstructorArePreserved() {
    val input = compileAndPackage(
      sources = mapOf(
        "contract/Workload" to """
          package contract;
          public interface Workload { String run(int scenario, int arg) throws Throwable; }
        """.trimIndent(),
        // Compact constructor validates (throws) and normalizes (mod 100).
        "app/Point" to """
          package app;
          public record Point(int x, int y) {
            public Point {
              if (x < 0 || y < 0) throw new IllegalArgumentException("neg");
              x = x % 100;
            }
          }
        """.trimIndent(),
        // Two-component record for equals/hashCode/toString via ObjectMethods.
        "app/Seg" to """
          package app;
          public record Seg(String label, int len) {}
        """.trimIndent(),
        "app/Harness" to """
          package app;
          public final class Harness implements contract.Workload {
            public String run(int scenario, int arg) throws Throwable {
              switch (scenario) {
                case 0: { // canonical construction + component accessors (+ normalization via x%100)
                  Point p = new Point(arg, arg);
                  return "x=" + p.x() + ",y=" + p.y();
                }
                case 1: { // equals + hashCode agreement across equal and unequal instances
                  Seg a1 = new Seg("k", arg);
                  Seg a2 = new Seg("k", arg);
                  Seg b  = new Seg("k", arg + 1);
                  return "eq=" + a1.equals(a2) + ",hc=" + (a1.hashCode() == a2.hashCode())
                       + ",neq=" + a1.equals(b) + ",self=" + a1.equals(a1);
                }
                case 2: { // toString component portion (class-name prefix stripped)
                  String t = new Seg("lbl", arg).toString();
                  return t.substring(t.indexOf('['));
                }
                case 3: { // compact-constructor validation path throws for negatives
                  Point p = new Point(-arg - 1, 3);
                  return "unreached=" + p.x();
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
      val output = dir.resolve("record-$seed.jar")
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

          for (arg in intArrayOf(0, 1, 2, 7, 42, 99, 100, 150, 1000)) {
            differential(0, arg) // construct + normalize
            differential(1, arg) // equals/hashCode
            differential(2, arg) // toString components
            differential(3, arg) // compact-ctor validation throw
          }

          // Engine-agnostic oracles.
          assertEquals(listOf("return", "x=50,y=150"), left.run(0, 150)) // x normalized 150 % 100 = 50
          assertEquals(listOf("return", "x=50,y=150"), right.run(0, 150))
          assertEquals(listOf("return", "eq=true,hc=true,neq=false,self=true"), left.run(1, 10))
          assertEquals(listOf("return", "eq=true,hc=true,neq=false,self=true"), right.run(1, 10))
          assertEquals(listOf("return", "[label=lbl, len=10]"), left.run(2, 10))
          assertEquals(listOf("return", "[label=lbl, len=10]"), right.run(2, 10))
          assertEquals(listOf("throw", "java.lang.IllegalArgumentException", "neg"), left.run(3, 0))
          assertEquals(listOf("throw", "java.lang.IllegalArgumentException", "neg"), right.run(3, 0))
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
