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
 * Differential coverage for *abrupt completion* under the full STRONG (non-virtualization) pipeline,
 * as an execute-and-compare. These are the shapes a control-flow / flatten / call-indirection
 * rewriter is most likely to get subtly wrong, and which no existing non-VM fixture covers:
 *
 *  - labeled `break`/`continue` jumping across more than one enclosing loop (the jump target must
 *    survive block reordering);
 *  - a `break` out of a loop whose body is a `try`/`finally` -- the non-local jump must still run the
 *    `finally` exactly once per iteration, including the breaking one;
 *  - a `return` inside `finally` that overrides both a normal `return` and an in-flight exception
 *    (JVM finally duplication / exception-table handling).
 *
 * `VirtualExceptionTest` exercises `finallyOverride` only through virtualization; here it runs through
 * the ordinary STRONG passes with `excludeVirtualization=.*`. Everything executes inside the artifact;
 * `contract.*` is kept and `app.Harness` resolved via the mapping; several seeds.
 */
class AbruptControlFlowDifferentialTest {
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

  @Test fun labeledJumpsFinallyCrossingAndReturnInFinallyArePreserved() {
    val input = compileAndPackage(
      sources = mapOf(
        "contract/Workload" to """
          package contract;
          public interface Workload { String run(int scenario, int arg) throws Throwable; }
        """.trimIndent(),
        "app/Flow" to """
          package app;
          final class Flow {
            static int finallyReturn(int v) {
              try {
                if (v < 0) throw new IllegalStateException("x");
                return v;
              } finally {
                if (v % 2 == 0) return 999; // overrides normal return AND swallows the exception
              }
            }
          }
        """.trimIndent(),
        "app/Harness" to """
          package app;
          public final class Harness implements contract.Workload {
            public String run(int scenario, int arg) throws Throwable {
              switch (scenario) {
                case 0: { // labeled break across two loops
                  int c = 0;
                  outer:
                  for (int i = 0; i < 5; i++) {
                    for (int j = 0; j < 5; j++) {
                      c++;
                      if (i * 5 + j == arg) break outer;
                    }
                  }
                  return "c=" + c;
                }
                case 1: { // labeled continue skips the rest of the outer body
                  int c = 0;
                  outer:
                  for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                      if (j == arg) continue outer;
                      c += i * 10 + j;
                    }
                  }
                  return "c=" + c;
                }
                case 2: { // break out of a try/finally loop body; finally runs each pass incl. the break
                  int ran = 0, c = 0;
                  loop:
                  for (int i = 0; i < 5; i++) {
                    try {
                      if (i == arg) break loop;
                      c += i;
                    } finally {
                      ran++;
                    }
                  }
                  return "c=" + c + ",ran=" + ran;
                }
                case 3: { // return-in-finally overriding return / swallowing exception
                  return "r=" + Flow.finallyReturn(arg);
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
      val output = dir.resolve("cflow-$seed.jar")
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

          for (arg in intArrayOf(-4, -3, -1, 0, 1, 2, 3, 4, 7, 12, 24, 1000)) {
            differential(0, arg) // labeled break
            differential(1, arg) // labeled continue
            differential(2, arg) // break across finally
            differential(3, arg) // return-in-finally
          }

          // Engine-agnostic oracles.
          assertEquals(listOf("return", "c=8"), left.run(0, 7))   // break at i=1,j=2 => 5+3 iters
          assertEquals(listOf("return", "c=8"), right.run(0, 7))
          assertEquals(listOf("return", "c=60"), left.run(1, 1))  // each i contributes i*10 before continue
          assertEquals(listOf("return", "c=60"), right.run(1, 1))
          assertEquals(listOf("return", "c=3,ran=4"), left.run(2, 3))  // 0+1+2, finally ran 4x
          assertEquals(listOf("return", "c=3,ran=4"), right.run(2, 3))
          assertEquals(listOf("return", "r=3"), left.run(3, 3))    // odd positive: normal return
          assertEquals(listOf("return", "r=3"), right.run(3, 3))
          assertEquals(listOf("return", "r=999"), left.run(3, 4))  // even: finally overrides
          assertEquals(listOf("return", "r=999"), right.run(3, 4))
          assertEquals(listOf("return", "r=999"), left.run(3, -4)) // even negative: finally swallows throw
          assertEquals(listOf("return", "r=999"), right.run(3, -4))
          assertEquals(listOf("throw", "java.lang.IllegalStateException", "x"), left.run(3, -3)) // odd negative: throws
          assertEquals(listOf("throw", "java.lang.IllegalStateException", "x"), right.run(3, -3))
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
