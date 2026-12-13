package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

/**
 * Cross-JVM execution matrix: runs the ORIGINAL and the OBFUSCATED artifact in a fresh `java`
 * subprocess on every JDK this machine exposes, and asserts the obfuscated output matches the
 * original on each JVM, and that the obfuscated output is identical across JVMs. Every other
 * execute/differential test runs only inside the test's own JVM; this is the only behavior check
 * against multiple JVM versions.
 *
 * JDKs are discovered from `java.home`, the `OBFARYN_TEST_JDKS` env var (path-separated JAVA_HOME
 * list), and each `~/.sdkman/candidates/java/` entry. The test runs on whatever is present (always at least the
 * running JVM) and is skipped only if, implausibly, no `java` launcher is found — so it exercises the
 * full local matrix (e.g. 17/21/25) while staying green on a minimal CI image. The obfuscated jar
 * targets Java 8 bytecode and uses only `java.base`, so it is valid input for every listed runtime.
 */
class MultiJvmExecutionMatrixTest {
  @TempDir lateinit var dir: Path

  private fun fixture(): Path = JavaJarFixture.compile(dir, mapOf(
    "app/Main" to """
      package app;
      public final class Main {
        public static void main(String[] a) {
          int[] xs = { -2147483648, -97, -1, 0, 1, 2, 7, 42, 1000, 2147483647 };
          StringBuilder sb = new StringBuilder();
          for (int x : xs) sb.append(step(x)).append(';');
          System.out.println(sb.toString());
        }
        static String step(int x) {
          long acc = 1469598103934665603L;
          for (int i = 0; i < 5; i++) acc = acc * 1099511628211L + (x ^ (i * 2654435761L));
          String tag;
          switch (Math.floorMod(x, 4)) {
            case 0: tag = "zero"; break; case 1: tag = "one"; break;
            case 2: tag = "two"; break; default: tag = "neg";
          }
          String s;
          try { s = "d:" + (100 / (x == 0 ? 0 : x)); } catch (ArithmeticException e) { s = "d:inf"; }
          return tag + ":" + acc + ":" + s + ":" + ("lit\u0000🌀" + Integer.toHexString(x));
        }
      }
    """.trimIndent(),
  ))

  private fun discoverJavas(): List<Path> {
    val homes = LinkedHashSet<String>()
    System.getProperty("java.home")?.let(homes::add)
    System.getenv("OBFARYN_TEST_JDKS")?.split(File.pathSeparator)?.filter { it.isNotBlank() }?.forEach(homes::add)
    val sdk = Paths.get(System.getProperty("user.home"), ".sdkman", "candidates", "java")
    if (Files.isDirectory(sdk)) Files.list(sdk).use { s -> s.filter(Files::isDirectory).forEach { homes.add(it.toString()) } }
    val seen = HashSet<String>()
    return homes.mapNotNull { h ->
      val launcher = Paths.get(h, "bin", "java")
      if (!Files.isExecutable(launcher)) return@mapNotNull null
      val real = launcher.toRealPath()           // dedupes the sdkman "current" symlink against its target
      if (seen.add(real.toString())) real else null
    }
  }

  private fun exec(java: Path, jar: Path): Pair<Int, String> {
    val p = ProcessBuilder(java.toString(), "-cp", jar.toString(), "app.Main").start()
    val out = p.inputStream.bufferedReader().readText()
    val err = p.errorStream.bufferedReader().readText()
    assertTrue(p.waitFor(90, TimeUnit.SECONDS), "timed out running $java on $jar")
    assertTrue(err.isBlank() || p.exitValue() == 0, "stderr from $java: $err")
    return p.exitValue() to out
  }

  @Test fun obfuscatedOutputRunsIdenticallyAcrossEveryInstalledJvm() {
    val input = fixture()
    // Rename off keeps app.Main invocable by name; everything else that transforms bodies is on.
    val config = ObfuscationConfig(
      applicationPackages = listOf("app"),
      stringEncryption = true, numberObfuscation = true,
      renameClasses = false, renameMethods = false, renameFields = false,
      integerArithmetic = true, maxArithmeticOperationsPerMethod = 4,
      controlFlowMode = ControlFlowMode.LIGHT, callIndirection = true,
      verifyOutput = true, seed = 20261213L)
    val output = dir.resolve("obf.jar")
    Obfuscator(config).obfuscate(input, output)

    val javas = discoverJavas()
    assumeTrue(javas.isNotEmpty(), "no java launcher discovered")

    val obfuscatedOutputs = LinkedHashMap<String, String>()
    for (java in javas) {
      val (origExit, origOut) = exec(java, input)
      val (obfExit, obfOut) = exec(java, output)
      assertEquals(0, origExit, "original exit on $java")
      assertEquals(0, obfExit, "obfuscated exit on $java")
      assertEquals(origOut, obfOut, "obfuscated output diverged from original on $java")
      obfuscatedOutputs[java.toString()] = obfOut
    }
    // The obfuscated artifact must be deterministic across JVM versions, not just equal to its own
    // original per JVM.
    val distinct = obfuscatedOutputs.values.toSet()
    assertEquals(1, distinct.size, "obfuscated output differs across JVMs: $obfuscatedOutputs")
  }
}
