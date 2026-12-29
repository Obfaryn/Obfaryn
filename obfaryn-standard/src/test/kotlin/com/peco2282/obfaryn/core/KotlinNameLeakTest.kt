package com.peco2282.obfaryn.core

import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.PrintStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile

/**
 * Scans the whole constant pool of compiler-produced classes for source identifiers. The value printed by
 * `toString()` is expected to change under `stripDataClassToString`; everything else has to behave the same.
 */
class KotlinNameLeakTest {
  @TempDir lateinit var dir: Path
  private val stdlib = File(Unit::class.java.protectionDomain.codeSource.location.toURI())
  private val coroutines = File(kotlinx.coroutines.CoroutineScope::class.java.protectionDomain.codeSource.location.toURI())

  private val source = """
    package app
    import kotlinx.coroutines.*
    @JvmInline value class SecretId(val secretRaw: Int)
    data class SecretUser(val secretName: String, val secretAge: Int, private val secretToken: Long)
    data class SecretInternal(internal val secretFoo: String, val secretBar: Int)
    data class SecretMangled(val secretId: SecretId, val secretBaz: Int)
    data object SecretOne
    class HandWritten(val n: Int) { override fun toString() = "HandWritten(n=" + n + ")" }
    object Named { override fun toString() = "Named" }
    class SecretService {
      suspend fun secretFetch(secretArg: Int): Int {
        val secretLocal = secretArg * 2; delay(1); yield(); return secretLocal + 1 }
      fun secretCast(x: Any?): SecretUser = x as SecretUser
    }
    object Main {
      @JvmStatic fun run(): String {
        val service = SecretService()
        val fetched = runBlocking { val secretVar = 5; delay(1); secretVar + service.secretFetch(3) }
        val cast = try { service.secretCast(null); "no" } catch (e: NullPointerException) { "npe" }
        return listOf(fetched, cast, service.secretCast(SecretUser("a", 1, 2L)).secretAge,
          SecretOne == SecretOne, HandWritten(3), Named, SecretInternal("q", 2).copy(secretBar = 3).secretBar).joinToString("|")
      }
      @JvmStatic fun texts(): String = listOf(SecretUser("a", 1, 2L), SecretInternal("q", 2), SecretMangled(SecretId(7), 8),
        SecretId(9), SecretOne).joinToString("|")
    }
  """.trimIndent()

  private fun call(jar: Path, method: String): Any? =
    URLClassLoader(arrayOf(jar.toUri().toURL(), stdlib.toURI().toURL(), coroutines.toURI().toURL()),
      ClassLoader.getSystemClassLoader().parent).use { it.loadClass("app.Main").getMethod(method).invoke(null) }

  /** Every UTF-8 constant, including ones only reachable through annotations. */
  private fun strings(bytes: ByteArray): List<String> {
    val found = mutableListOf<String>()
    val input = DataInputStream(bytes.inputStream(8, bytes.size - 8))
    var remaining = input.readUnsignedShort() - 1
    while (remaining > 0) {
      when (val tag = input.readUnsignedByte()) {
        1 -> found += input.readUTF()
        3, 4, 9, 10, 11, 12, 17, 18 -> input.readInt()
        5, 6 -> { input.readLong(); remaining-- }
        7, 8, 16, 19, 20 -> input.readUnsignedShort()
        15 -> { input.readUnsignedByte(); input.readUnsignedShort() }
        else -> error("constant pool tag $tag")
      }
      remaining--
    }
    return found
  }

  private fun check(target: String) {
    val file = dir.resolve("Main.kt").also { Files.write(it, source.toByteArray()) }
    val input = dir.resolve("input.jar")
    val log = ByteArrayOutputStream()
    val code = PrintStream(log).use { K2JVMCompiler().exec(it, "-no-stdlib", "-no-reflect", "-jvm-target", target,
      "-classpath", "$stdlib${File.pathSeparator}$coroutines", "-d", input.toString(), file.toString()) }
    assertEquals(0, code.code) { log.toString() }
    val output = dir.resolve("output.jar")
    Obfuscator(ObfuscationConfig(applicationPackages = listOf("app"), seed = 4, stringEncryption = false,
      numberObfuscation = false, stripKotlinMetadata = true, stripParameterNames = true, stripDataClassToString = true,
      stripGenericSignatures = true, keep = listOf("app.Main"), verifyOutput = true,
      classpath = listOf(stdlib.toPath(), coroutines.toPath()))).obfuscate(input, output)

    assertEquals("12|npe|1|true|HandWritten(n=3)|Named|3", call(input, "run"))
    assertEquals(call(input, "run"), call(output, "run"))
    assertEquals("a12|q2|78|9|", call(output, "texts"))
    val leaks = JarFile(output.toFile()).use { jar ->
      jar.entries().asSequence().filter { it.name.endsWith(".class") }.flatMap { entry ->
        strings(jar.getInputStream(entry).readBytes()).filter { "ecret" in it }.map { "${entry.name}: $it" }
      }.toList()
    }
    assertEquals(emptyList<String>(), leaks)
  }

  @Test fun jvm8Target() = check("1.8")
  @Test fun jvm17Target() = check("17")
}
