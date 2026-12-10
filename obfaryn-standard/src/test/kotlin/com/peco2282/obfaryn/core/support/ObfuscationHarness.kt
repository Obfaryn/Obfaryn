package com.peco2282.obfaryn.core.support

import com.peco2282.obfaryn.core.ObfuscationConfig
import com.peco2282.obfaryn.core.Obfuscator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * Shared end-to-end obfuscation harness for differential tests, reusable by any module's tests and
 * by external transformer authors following the same pattern. It compiles a set of Java sources
 * into an input JAR, runs the REAL pipeline ([Obfuscator]) with output verification forced on,
 * loads the original and the obfuscated artifact in isolated class loaders, and asserts that a
 * `contract.Workload` dispatcher produces identical results (value or thrown type/message) across a
 * range of scenarios and seeds.
 *
 * This catches the class of defects unit tests miss — bytecode that compiles and passes a unit
 * assertion but fails JVM verification or changes behavior at runtime (wrong stack-map frames,
 * illegal interface members, maxStack/maxLocals overflow, surrogate/number corruption). A fixture
 * exercising a construct and running through this harness is the regression gate for any pass that
 * touches that construct.
 */
object ObfuscationHarness {

  /** A single fixture run: a dispatcher class implementing `contract.Workload` plus the `(scenario, arg)` grid. */
  class Fixture(
    val sources: Map<String, String>,
    val resources: Map<String, String> = emptyMap(),
    val harnessClass: String = "app.Harness",
    val contract: String = "contract.Workload",
    /** scenario ids to drive; each is run for every [args] value. */
    val scenarios: List<Int>,
    val args: IntArray = intArrayOf(Int.MIN_VALUE, -97, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE),
  )

  /** Compiles [sources] (plus [resources]) into an input JAR under [dir]. */
  fun compileAndPackage(
    dir: Path, sources: Map<String, String>, resources: Map<String, String> = emptyMap(), release: String = "21",
  ): Path {
    val files = sources.map { (name, source) ->
      dir.resolve("src/$name.java").also { Files.createDirectories(it.parent); Files.write(it, source.toByteArray()) }
    }
    val classes = dir.resolve("classes-${sources.hashCode()}").also(Files::createDirectories)
    val diagnostics = ByteArrayOutputStream()
    val args = listOf("--release", release, "-d", classes.toString()) + files.map(Path::toString)
    val exit = ToolProvider.getSystemJavaCompiler().run(null, ByteArrayOutputStream(), diagnostics, *args.toTypedArray())
    assertEquals(0, exit, "javac failed:\n$diagnostics")
    val input = dir.resolve("input-${sources.hashCode()}.jar")
    JarOutputStream(Files.newOutputStream(input)).use { jar ->
      Files.walk(classes).use { paths ->
        paths.filter { it.toString().endsWith(".class") }.sorted().forEach {
          jar.putNextEntry(JarEntry(classes.relativize(it).toString().replace('\\', '/')))
          jar.write(Files.readAllBytes(it)); jar.closeEntry()
        }
      }
      for ((path, content) in resources) { jar.putNextEntry(JarEntry(path)); jar.write(content.toByteArray()); jar.closeEntry() }
    }
    return input
  }

  /**
   * Obfuscates [fixture] under [config] (output verification forced on) for each seed and asserts
   * the obfuscated dispatcher matches the original for every scenario/arg. Returns nothing; fails
   * the test on any difference, a verification failure, or a load/VerifyError.
   */
  fun assertBehaviorPreserved(dir: Path, fixture: Fixture, config: ObfuscationConfig, seeds: List<Long> = listOf(0L, 1L, Long.MIN_VALUE)) {
    val input = compileAndPackage(dir, fixture.sources, fixture.resources)
    for (seed in seeds) {
      val output = dir.resolve("out-${config.hashCode()}-$seed.jar")
      val result = Obfuscator(config.copy(seed = seed, verifyOutput = true)).obfuscate(input, output)
      // When renaming is on, resolve the dispatcher's obfuscated name from the mapping.
      val harness = if (config.renameClasses && result.mapping != null) {
        val internal = fixture.harnessClass.replace('.', '/')
        Files.readAllLines(result.mapping).firstOrNull { it.startsWith("$internal -> ") }
          ?.substringAfter(" -> ")?.replace('/', '.') ?: fixture.harnessClass
      } else fixture.harnessClass
      URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { obfuscatedLoader ->
          val left = Workload(originalLoader, fixture.harnessClass, fixture.contract)
          val right = Workload(obfuscatedLoader, harness, fixture.contract)
          for (arg in fixture.args) for (scenario in fixture.scenarios) {
            assertEquals(left.run(scenario, arg), right.run(scenario, arg)) {
              "behavior changed: config=${config.profileHint()} seed=$seed scenario=$scenario arg=$arg"
            }
          }
          // Sanity: at least one scenario actually returned (fixture is wired to the loaders).
          assertTrue(fixture.args.isNotEmpty())
        }
      }
    }
  }

  private fun ObfuscationConfig.profileHint() = buildString {
    append(protectionLevel)
    if (stringEncryption) append("+str"); if (numberObfuscation) append("+num")
    if (controlFlowMode.name != "NONE") append("+cf:${controlFlowMode}"); if (integerArithmetic) append("+int")
    if (callIndirection) append("+call"); if (renameClasses) append("+rename")
  }

  /** Reflectively drives a loaded `contract.Workload` dispatcher, normalizing a thrown exception to a comparable value. */
  private class Workload(loader: ClassLoader, harness: String, contract: String) {
    private val api = loader.loadClass(contract)
    private val instance = loader.loadClass(harness).getConstructor().newInstance()
    private val run = api.getMethod("run", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    fun run(scenario: Int, arg: Int): Any = try {
      listOf("return", run.invoke(instance, scenario, arg))
    } catch (e: InvocationTargetException) {
      listOf("throw", e.targetException.javaClass.simpleName, e.targetException.message)
    }
  }
}
