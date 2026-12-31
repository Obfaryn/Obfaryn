package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.standard.AssemblyModule
import com.peco2282.obfaryn.standard.AssemblySession
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.*
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/**
 * Several artifacts of one cross-artifact assembly may each externalize their string/number constants
 * into a resource-backed store. Each store would otherwise land at the same fixed resource path behind a
 * reader class of the same name, so on a shared class loader the first archive's store would shadow the
 * rest. These tests prove the per-artifact namespacing keeps each store independent.
 */
class AssemblyExternalConstantStoreTest {
  private val alphaString = "ALPHA-SECRET-STRING-\u0414\uD83D\uDE00"
  private val betaString = "BETA-SECRET-STRING-\u00e9\u0000"
  private val gammaString = "GAMMA-SECRET-STRING-\u651b\u00e9\uD83C\uDF00"
  private val alphaNumber = 1_700_000_001
  private val betaNumber = 1_700_000_002
  private val gammaNumber = 1_700_000_003

  /** A class with s() -> a string literal and n() -> an int literal, both externalization candidates. */
  private fun holder(internalName: String, text: String, number: Int): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(V1_8, ACC_PUBLIC, internalName, null, "java/lang/Object", null)
    cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode(); visitVarInsn(ALOAD, 0); visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(RETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.visitMethod(ACC_PUBLIC or ACC_STATIC, "s", "()Ljava/lang/String;", null, null).apply {
      visitCode(); visitLdcInsn(text); visitInsn(ARETURN); visitMaxs(1, 0); visitEnd()
    }
    cw.visitMethod(ACC_PUBLIC or ACC_STATIC, "n", "()I", null, null).apply {
      visitCode(); visitLdcInsn(number); visitInsn(IRETURN); visitMaxs(1, 0); visitEnd()
    }
    cw.visitEnd()
    return cw.toByteArray()
  }

  private fun jar(path: Path, entries: Map<String, ByteArray>): Path {
    JarOutputStream(Files.newOutputStream(path)).use { out ->
      for ((name, data) in entries) { out.putNextEntry(JarEntry(name)); out.write(data); out.closeEntry() }
    }
    return path
  }

  private fun storePaths(jarPath: Path): List<String> = JarFile(jarPath.toFile()).use { jar ->
    jar.entries().asSequence().map { it.name }.filter { it.startsWith("META-INF/obfaryn/c") }.sorted().toList()
  }

  private fun readerClasses(jarPath: Path): List<String> = JarFile(jarPath.toFile()).use { jar ->
    jar.entries().asSequence().map { it.name }
      .filter { it.startsWith("com/peco2282/obfaryn/runtime/ConstantStore") && it.endsWith(".class") }
      .map { it.removeSuffix(".class") }.sorted().toList()
  }

  private fun externalizing(id: String, pkg: String, input: Path, output: Path, seed: Long) = AssemblyModule(
    id, input, output,
    ObfuscationConfig(
      applicationPackages = listOf(pkg),
      stringEncryption = true, externalizeStrings = true,
      numberObfuscation = true, externalizeNumbers = true,
      verifyOutput = true, seed = seed,
    ),
  )

  @Test fun eachArtifactGetsAnIndependentStoreThatSurvivesASharedClassLoader(@TempDir dir: Path) {
    val alphaIn = jar(dir.resolve("alpha-in.jar"), mapOf("api/Alpha.class" to holder("api/Alpha", alphaString, alphaNumber)))
    val betaIn = jar(dir.resolve("beta-in.jar"), mapOf("app/Beta.class" to holder("app/Beta", betaString, betaNumber)))
    val alphaOut = dir.resolve("alpha-out.jar")
    val betaOut = dir.resolve("beta-out.jar")

    // Rename off so the test can invoke by the original names; the store materializes post-rename either
    // way. Both artifacts externalize, which the single-universe guard used to forbid.
    val result = AssemblySession(
      modules = listOf(
        externalizing("alpha", "api", alphaIn, alphaOut, seed = 1),
        externalizing("beta", "app", betaIn, betaOut, seed = 2),
      ),
      renameConfig = ObfuscationConfig(renameClasses = false, renameMethods = false, renameFields = false, seed = 7),
    ).run()

    assertEquals(setOf("alpha", "beta"), result.outputs.keys)

    // Structural proof: the two stores live at distinct resource paths behind distinctly named readers,
    // so neither shadows the other on one loader. The first externalizer keeps the canonical name/path.
    assertEquals(listOf("META-INF/obfaryn/c0"), storePaths(alphaOut)) { "first externalizer keeps the canonical store path" }
    assertEquals(listOf("META-INF/obfaryn/c1"), storePaths(betaOut)) { "the second externalizer gets a distinct store path" }
    assertEquals(listOf("com/peco2282/obfaryn/runtime/ConstantStore"), readerClasses(alphaOut))
    assertEquals(listOf("com/peco2282/obfaryn/runtime/ConstantStore_1"), readerClasses(betaOut))

    // Behavioral proof: both JARs on ONE class loader (parent = bootstrap, so the originals on the test
    // classpath are invisible). Each class decodes its OWN store; without namespacing beta would read
    // alpha's store (first c0 wins) and return the wrong value or throw.
    URLClassLoader(arrayOf(alphaOut.toUri().toURL(), betaOut.toUri().toURL()), null).use { loader ->
      val alpha = loader.loadClass("api.Alpha")
      val beta = loader.loadClass("app.Beta")
      assertEquals(alphaString, alpha.getMethod("s").invoke(null)) { "alpha decodes its own string store" }
      assertEquals(betaString, beta.getMethod("s").invoke(null)) { "beta decodes its own string store, not alpha's" }
      assertEquals(alphaNumber, alpha.getMethod("n").invoke(null)) { "alpha reconstructs its own number" }
      assertEquals(betaNumber, beta.getMethod("n").invoke(null)) { "beta reconstructs its own number" }
    }

    // The externalized payloads really left the bytecode (otherwise the test would pass trivially).
    assertFalse(JarFile(alphaOut.toFile()).use { j -> j.getInputStream(j.getJarEntry("api/Alpha.class")).readBytes() }
      .toString(Charsets.ISO_8859_1).contains(alphaString)) { "alpha's literal moved into its store" }
  }

  @Test fun threeExternalizingArtifactsEachKeepTheirOwnStoreOnOneLoader(@TempDir dir: Path) {
    // Beyond two: the namespace token is the externalizing artifact's ordinal (index + 1), so the third
    // externalizer must land at c2 behind ConstantStore_2 with no collision or off-by-one against c1.
    val alphaIn = jar(dir.resolve("alpha-in.jar"), mapOf("api/Alpha.class" to holder("api/Alpha", alphaString, alphaNumber)))
    val betaIn = jar(dir.resolve("beta-in.jar"), mapOf("app/Beta.class" to holder("app/Beta", betaString, betaNumber)))
    val gammaIn = jar(dir.resolve("gamma-in.jar"), mapOf("svc/Gamma.class" to holder("svc/Gamma", gammaString, gammaNumber)))
    val alphaOut = dir.resolve("alpha-out.jar")
    val betaOut = dir.resolve("beta-out.jar")
    val gammaOut = dir.resolve("gamma-out.jar")

    val result = AssemblySession(
      modules = listOf(
        externalizing("alpha", "api", alphaIn, alphaOut, seed = 1),
        externalizing("beta", "app", betaIn, betaOut, seed = 2),
        externalizing("gamma", "svc", gammaIn, gammaOut, seed = 3),
      ),
      renameConfig = ObfuscationConfig(renameClasses = false, renameMethods = false, renameFields = false, seed = 7),
    ).run()

    assertEquals(setOf("alpha", "beta", "gamma"), result.outputs.keys)

    // The first externalizer keeps the canonical store; each later one gets the next distinct ordinal.
    assertEquals(listOf("META-INF/obfaryn/c0"), storePaths(alphaOut)) { "first externalizer keeps the canonical store path" }
    assertEquals(listOf("META-INF/obfaryn/c1"), storePaths(betaOut)) { "second externalizer gets c1" }
    assertEquals(listOf("META-INF/obfaryn/c2"), storePaths(gammaOut)) { "third externalizer gets c2, not a reused c1" }
    assertEquals(listOf("com/peco2282/obfaryn/runtime/ConstantStore"), readerClasses(alphaOut))
    assertEquals(listOf("com/peco2282/obfaryn/runtime/ConstantStore_1"), readerClasses(betaOut))
    assertEquals(listOf("com/peco2282/obfaryn/runtime/ConstantStore_2"), readerClasses(gammaOut))

    // All three on ONE loader: each decodes its own string and number store, none shadowing another.
    URLClassLoader(arrayOf(alphaOut.toUri().toURL(), betaOut.toUri().toURL(), gammaOut.toUri().toURL()), null).use { loader ->
      val alpha = loader.loadClass("api.Alpha")
      val beta = loader.loadClass("app.Beta")
      val gamma = loader.loadClass("svc.Gamma")
      assertEquals(alphaString, alpha.getMethod("s").invoke(null)) { "alpha decodes its own string store" }
      assertEquals(betaString, beta.getMethod("s").invoke(null)) { "beta decodes its own string store" }
      assertEquals(gammaString, gamma.getMethod("s").invoke(null)) { "gamma decodes its own string store, not c0/c1" }
      assertEquals(alphaNumber, alpha.getMethod("n").invoke(null)) { "alpha reconstructs its own number" }
      assertEquals(betaNumber, beta.getMethod("n").invoke(null)) { "beta reconstructs its own number" }
      assertEquals(gammaNumber, gamma.getMethod("n").invoke(null)) { "gamma reconstructs its own number" }
    }
  }

  @Test fun loadingBothOrdersIsConsistentRegardlessOfClassLoaderSearchOrder(@TempDir dir: Path) {
    // Put beta first on the loader's search path: beta is the namespaced one (c1), so order cannot let
    // one store answer for the other.
    val alphaIn = jar(dir.resolve("alpha-in.jar"), mapOf("api/Alpha.class" to holder("api/Alpha", alphaString, alphaNumber)))
    val betaIn = jar(dir.resolve("beta-in.jar"), mapOf("app/Beta.class" to holder("app/Beta", betaString, betaNumber)))
    val alphaOut = dir.resolve("alpha-out.jar")
    val betaOut = dir.resolve("beta-out.jar")
    AssemblySession(
      modules = listOf(
        externalizing("alpha", "api", alphaIn, alphaOut, seed = 1),
        externalizing("beta", "app", betaIn, betaOut, seed = 2),
      ),
      renameConfig = ObfuscationConfig(renameClasses = false, renameMethods = false, renameFields = false, seed = 7),
    ).run()
    URLClassLoader(arrayOf(betaOut.toUri().toURL(), alphaOut.toUri().toURL()), null).use { loader ->
      assertEquals(betaString, loader.loadClass("app.Beta").getMethod("s").invoke(null))
      assertEquals(alphaString, loader.loadClass("api.Alpha").getMethod("s").invoke(null))
    }
  }
}
