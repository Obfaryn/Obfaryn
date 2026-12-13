package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.protection.TransformationBudget
import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/**
 * Differential coverage for Kotlin lambdas and SAM conversions compiled to `invokedynamic`
 * (`-Xlambdas=indy -Xsam-conversions=indy`). Java indy lambdas were already covered; Kotlin's were
 * exercised only as plain anonymous classes. An obfuscator must carry the `invokedynamic`
 * instruction's bootstrap-method handle and constant arguments through every pass that rewrites
 * method references/owners (rename, call indirection, control flow). The fixture is asserted to
 * actually contain `invokedynamic`, so the test cannot pass vacuously if a compiler default changes.
 *
 * A divergence is a behavior-non-preservation bug candidate in indy handling, not a test to relax.
 */
class KotlinIndyLambdaDifferentialTest {
  @TempDir lateinit var dir: Path
  private val stdlib: File get() = File(Unit::class.java.protectionDomain.codeSource.location.toURI())

  private val source = """
    package lam
    fun triple(x: Int): Int = x * 3
    fun higher(x: Int, f: (Int) -> Int): Int = f(x) + 1

    fun run(scenario: Int, arg: Int): String = when (scenario) {
      0 -> { val f: (Int) -> Int = { it * 2 + arg }; (0..3).map(f).joinToString(",") }
      1 -> { val g: (Int, Int) -> Int = { a, b -> a * b - arg }; "${'$'}{g(arg, 7)}:${'$'}{g(3, 4)}" }
      2 -> (0..4).map(::triple).map { it + arg }.joinToString("|")   // callable reference -> indy
      3 -> {                                                          // SAM conversion -> indy
        val items = mutableListOf("bb", "a", "cccc", "ddd")
        items.sortWith(Comparator { x, y -> (x.length - y.length) * (if (arg < 0) -1 else 1) })
        items.joinToString(",")
      }
      4 -> { val cap = arg xor 0x1234; higher(arg) { it + cap } .toString() } // capturing lambda
      5 -> {
        val fns: List<(Int) -> Int> = listOf({ it + 1 }, { it * it }, { arg - it })
        fns.fold(arg) { acc, fn -> fn(acc) }.toString()
      }
      else -> "na"
    }
  """.trimIndent()

  private fun compile(sourceFile: Path, out: Path) {
    val diagnostics = ByteArrayOutputStream()
    val exit = PrintStream(diagnostics).use {
      K2JVMCompiler().exec(it, "-no-stdlib", "-no-reflect", "-jvm-target", "1.8",
        "-Xlambdas=indy", "-Xsam-conversions=indy",
        "-classpath", stdlib.toString(), "-d", out.toString(), sourceFile.toString())
    }
    assertEquals(ExitCode.OK, exit, diagnostics.toString())
  }

  private fun packageJar(classesDir: Path, jar: Path) {
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      Files.walk(classesDir).use { paths ->
        paths.filter { it.toString().endsWith(".class") }.sorted().forEach { p ->
          out.putNextEntry(JarEntry(classesDir.relativize(p).toString().replace('\\', '/')))
          out.write(Files.readAllBytes(p)); out.closeEntry()
        }
      }
    }
  }

  private fun hasInvokeDynamic(jar: Path): Boolean = JavaJarFixture.classes(jar).any { node ->
    node.methods.any { m -> m.instructions.any { it is InvokeDynamicInsnNode } }
  }

  @Test fun kotlinInvokedynamicLambdasArePreservedUnderStrongTransforms() {
    val sourceFile = dir.resolve("Lambdas.kt").also { Files.write(it, source.toByteArray()) }
    val classesDir = dir.resolve("classes")
    compile(sourceFile, classesDir)
    val input = dir.resolve("lam.jar")
    packageJar(classesDir, input)
    assertTrue(hasInvokeDynamic(input),
      "fixture must compile lambdas to invokedynamic, else the test is vacuous")

    val args = intArrayOf(Int.MIN_VALUE, -97, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE)
    val stdlibUrl = stdlib.toURI().toURL()
    for (seed in listOf(0L, 1L, 20261213L, Long.MIN_VALUE)) {
      val output = dir.resolve("lam-$seed.jar")
      // Rename off so lam.LambdasKt stays loadable by name; bodies still fully transformed.
      val config = ObfuscationConfig(
        applicationPackages = listOf("lam"), seed = seed,
        stringEncryption = true, numberObfuscation = true,
        renameClasses = false, renameMethods = false, renameFields = false,
        integerArithmetic = true, maxArithmeticOperationsPerMethod = 4,
        controlFlowMode = ControlFlowMode.LIGHT, callIndirection = true, prelinkCalls = true,
        excludeVirtualization = listOf(".*"), verifyOutput = true,
        transformationBudget = TransformationBudget(10000, 256, 1024, 300, 60000))
      Obfuscator(config).obfuscate(input, output)
      assertTrue(hasInvokeDynamic(output), "invokedynamic must survive obfuscation seed=$seed")

      URLClassLoader(arrayOf(input.toUri().toURL(), stdlibUrl), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL(), stdlibUrl), null).use { obfuscatedLoader ->
          val left = Lambdas(originalLoader)
          val right = Lambdas(obfuscatedLoader)
          for (scenario in 0..6) for (arg in args)
            assertEquals(left.run(scenario, arg), right.run(scenario, arg),
              "behavior changed: seed=$seed scenario=$scenario arg=$arg")
        }
      }
    }
  }

  private class Lambdas(loader: ClassLoader) {
    private val kt = loader.loadClass("lam.LambdasKt")
    private val run = kt.getMethod("run", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    fun run(scenario: Int, arg: Int): Any = try {
      listOf("return", run.invoke(null, scenario, arg))
    } catch (e: InvocationTargetException) {
      listOf("throw", e.targetException.javaClass.name, e.targetException.message)
    }
  }
}
