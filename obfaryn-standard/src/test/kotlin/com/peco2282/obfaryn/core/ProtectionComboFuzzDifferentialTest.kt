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
import java.util.Random
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * Property-based differential fuzzer over the PROTECTION-CONFIGURATION space. `FuzzDifferentialTest`
 * randomizes the program but pins one fixed STRONG-ish profile (rename off); this complements it by
 * randomizing the *combination of passes* (a valid random subset, including renaming, package
 * flattening and signature stripping) against a generated program whose surface spans arithmetic,
 * nested loops, an enum + String `switch`, and a `try/catch(ArithmeticException)/finally`. For each
 * seeded case it obfuscates with `verifyOutput = true` and asserts the obfuscated dispatcher matches
 * the original over an argument grid.
 *
 * Deterministic by default (fixed master seed) so a failure reproduces; override with the env vars
 * `OBFARYN_COMBO_FUZZ_SEED` and `OBFARYN_COMBO_FUZZ_CASES`. On any divergence the generating seed, the
 * selected pass combination, and the generated source are written under `build/fuzz-combo-failures/`
 * and printed, so a divergence is a self-contained bug-candidate repro.
 */
class ProtectionComboFuzzDifferentialTest {
  @TempDir lateinit var dir: Path

  private val masterSeed = System.getenv("OBFARYN_COMBO_FUZZ_SEED")?.toLongOrNull() ?: 20261214L
  private val cases = System.getenv("OBFARYN_COMBO_FUZZ_CASES")?.toIntOrNull() ?: 10

  private fun compileAndPackage(sources: Map<String, String>, tag: Int): Path {
    val files = sources.map { (name, source) ->
      dir.resolve("src$tag/$name.java").also { Files.createDirectories(it.parent); Files.write(it, source.toByteArray()) }
    }
    val classes = dir.resolve("classes$tag"); Files.createDirectories(classes)
    val diagnostics = ByteArrayOutputStream()
    val args = listOf("--release", "21", "-d", classes.toString()) + files.map(Path::toString)
    val exit = ToolProvider.getSystemJavaCompiler().run(null, ByteArrayOutputStream(), diagnostics, *args.toTypedArray())
    assertEquals(0, exit, "javac failed for case $tag:\n$diagnostics")
    val input = dir.resolve("input$tag.jar")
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

  private fun generate(rnd: Random): String {
    val ops = listOf("+", "-", "*", "|", "&", "^")
    val cmps = listOf("<", "<=", ">", ">=", "==", "!=")
    val op1 = ops[rnd.nextInt(ops.size)]; val op2 = ops[rnd.nextInt(ops.size)]
    val shift = 1 + rnd.nextInt(31)
    val c1 = rnd.nextLong(); val c2 = rnd.nextLong()
    val loopBound = 1 + rnd.nextInt(6)
    val div = listOf(1, 2, 3, 5, 7)[rnd.nextInt(5)]
    val cmp = cmps[rnd.nextInt(cmps.size)]
    return """
      package app;
      public final class Harness implements contract.Workload {
        static final String[] TAGS = {"aa", "bb", "cc"};
        enum E { P, Q, R }
        static long step(int x) {
          long a = ${c1}L;
          for (int i = 0; i < $loopBound; i++) {
            a = a $op1 (x + i);
            a ^= (a >>> $shift);
            if ((a & 1L) == 0) a = a $op2 ${c2}L; else a -= i;
          }
          return a;
        }
        static String classify(int x) {
          switch (Math.floorMod(x, 4)) {
            case 0:  return TAGS[0];
            case 1:  return TAGS[1] + E.P.name();
            case 2:  return TAGS[2] + E.values()[Math.floorMod(x, 3)];
            default: return "d" + Math.floorMod(x, 7);
          }
        }
        static int guarded(int x) {
          try { return 1000 / (x % $div); }
          catch (ArithmeticException e) { return -1; }
          finally { TAGS[0].length(); }
        }
        public String run(int scenario, int arg) {
          long s = step(arg);
          int g = guarded(arg);
          String c = classify(arg);
          return s + "|" + g + "|" + c + "|" + (arg $cmp 0);
        }
      }
    """.trimIndent()
  }

  private data class Combo(val label: String, val config: ObfuscationConfig)

  private fun pickCombo(rnd: Random, base: ObfuscationConfig): Combo {
    val on = StringBuilder()
    var c = base.copy(protectionLevel = if (rnd.nextBoolean()) ProtectionLevel.STRONG else ProtectionLevel.STANDARD)
    on.append(c.protectionLevel)
    if (rnd.nextBoolean()) { c = c.copy(stringEncryption = true); on.append("+str") }
    if (rnd.nextBoolean()) { c = c.copy(numberObfuscation = true); on.append("+num") }
    if (rnd.nextBoolean()) { c = c.copy(renameClasses = true, renameMethods = true, renameFields = true); on.append("+rename") }
    if (rnd.nextBoolean()) { c = c.copy(controlFlowMode = ControlFlowMode.LIGHT); on.append("+flow") }
    if (rnd.nextBoolean()) { c = c.copy(integerArithmetic = true, maxArithmeticOperationsPerMethod = 1 + rnd.nextInt(6)); on.append("+int") }
    val calls = rnd.nextBoolean()
    if (calls) { c = c.copy(callIndirection = true); on.append("+call") }
    if (calls && rnd.nextBoolean()) { c = c.copy(prelinkCalls = true); on.append("+prelink") } // prelink requires call indirection
    if (rnd.nextBoolean()) { c = c.copy(flattenPackages = true, targetPackage = "app"); on.append("+flatten") }
    if (rnd.nextBoolean()) { c = c.copy(stripGenericSignatures = true); on.append("+stripsig") }
    return Combo(on.toString(), c)
  }

  @Test fun randomizedProtectionCombinationsPreserveBehavior() {
    val contract = mapOf(
      "contract/Workload" to """
        package contract;
        public interface Workload { String run(int scenario, int arg) throws Throwable; }
      """.trimIndent()
    )
    val base = ObfuscationConfig(
      applicationPackages = listOf("app"),
      protectionLevel = ProtectionLevel.STANDARD,
      controlFlowMode = ControlFlowMode.NONE,
      excludeVirtualization = listOf(".*"),
      verifyOutput = true,
      transformationBudget = TransformationBudget(10000, 256, 1024, 300, 60000),
    )
    val master = Random(masterSeed)
    val args = intArrayOf(Int.MIN_VALUE, -97, -7, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE)
    println("ProtectionComboFuzz master seed=$masterSeed cases=$cases")

    for (case in 0 until cases) {
      val caseSeed = master.nextLong()
      val rnd = Random(caseSeed)
      val source = generate(rnd)
      val combo = pickCombo(rnd, base.copy(seed = caseSeed))
      val input = compileAndPackage(contract + ("app/Harness" to source), case)
      val output = dir.resolve("combo-fuzz-$case.jar")
      val result = Obfuscator(combo.config).obfuscate(input, output)
      val harness = result.mapping?.let { m ->
        Files.readAllLines(m).firstOrNull { it.startsWith("app/Harness -> ") }?.substringAfter(" -> ")?.replace('/', '.')
      } ?: "app.Harness"

      URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { transformedLoader ->
          val left = Workload(originalLoader, "app.Harness")
          val right = Workload(transformedLoader, harness)
          for (arg in args) {
            val a = left.run(0, arg); val b = right.run(0, arg)
            if (a != b) {
              val fails = dir.resolve("fuzz-combo-failures").also(Files::createDirectories)
              val repro = "// caseSeed=$caseSeed combo=${combo.label} arg=$arg\n// expected=$a actual=$b\n$source"
              Files.write(fails.resolve("case-$case.java"), repro.toByteArray())
              fail<Unit>("divergence: caseSeed=$caseSeed combo=${combo.label} arg=$arg expected=$a actual=$b\nsource:\n$source")
            }
          }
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
