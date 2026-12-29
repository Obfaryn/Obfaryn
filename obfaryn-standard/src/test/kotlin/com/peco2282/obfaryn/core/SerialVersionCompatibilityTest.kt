package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.fixtures.DifferentialRun
import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import com.peco2282.obfaryn.standard.AssemblyModule
import com.peco2282.obfaryn.standard.AssemblySession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path

/** Streams written by the original program must still be readable by the obfuscated one, and vice versa. */
class SerialVersionCompatibilityTest {
  @TempDir lateinit var dir: Path

  private val sources = mapOf(
    "app/Main" to """package app; import java.io.*; public class Main {
      public static byte[] write() throws Exception { ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ObjectOutputStream o = new ObjectOutputStream(b)) { o.writeObject(new Account(7)); o.writeObject(new Account.Closed("x")); }
        return b.toByteArray(); }
      public static String read(byte[] bytes) throws Exception {
        try (ObjectInputStream i = new ObjectInputStream(new ByteArrayInputStream(bytes)) {
          protected Class<?> resolveClass(ObjectStreamClass d) throws IOException, ClassNotFoundException {
            try { return Class.forName(d.getName(), false, Main.class.getClassLoader()); }
            catch (ClassNotFoundException e) { return super.resolveClass(d); } }
        }) { return ((Account) i.readObject()).total() + "/" + ((Account.Closed) i.readObject()).getMessage(); } } }""",
    "app/Account" to """package app; public class Account implements java.io.Serializable {
      static int created; int amount; protected Helper helper; static { created = 1; }
      Account(int amount) { this.amount = amount; }
      int total() { return amount * 3; } Helper helper() { return helper; }
      public static class Closed extends IllegalStateException { Closed(String m) { super(m); } int code() { return 4; } } }""",
    "app/Helper" to "package app; public class Helper implements java.io.Serializable { int v = 1; int twice() { return v * 2; } }",
  )
  private val config = ObfuscationConfig(applicationPackages = listOf("app"), seed = 42, stringEncryption = true,
    numberObfuscation = true, callIndirection = true, floatingPointConstantFields = true,
    keep = listOf("app.Main"), excludeRenaming = listOf(".*Closed"), verifyOutput = true)

  private fun <T> load(jar: Path, action: (Class<*>) -> T): T =
    URLClassLoader(arrayOf(jar.toUri().toURL()), ClassLoader.getSystemClassLoader().parent).use {
      action(it.loadClass("app.Main"))
    }
  private fun write(jar: Path) = load(jar) { it.getMethod("write").invoke(null) as ByteArray }
  private fun read(jar: Path, bytes: ByteArray) =
    load(jar) { it.getMethod("read", ByteArray::class.java).invoke(null, bytes) as String }

  private fun check(config: ObfuscationConfig) {
    val input = DifferentialRun.compile(dir, sources)
    val output = dir.resolve("output.jar")
    Obfuscator(config).obfuscate(input, output)
    assertEquals("21/x", read(input, write(input)))
    assertEquals("21/x", read(output, write(input)))
    assertEquals("21/x", read(input, write(output)))
  }

  /** A directly serializable class keeps its name without any rule; other classes need one. */
  @Test fun keptClassesExchangeStreamsWithTheOriginal() {
    check(config)
    val pinned = JavaJarFixture.classes(dir.resolve("output.jar"))
      .filter { node -> node.fields.any { it.name == "serialVersionUID" } }.map { it.name }.toSet()
    assertEquals(setOf("app/Account", "app/Account\$Closed", "app/Helper"), pinned)
  }

  @Test fun renamedClassGainsNoVersion() {
    val input = DifferentialRun.compile(dir, sources)
    val output = dir.resolve("output.jar")
    Obfuscator(config.copy(excludeRenaming = emptyList())).obfuscate(input, output)
    val nodes = JavaJarFixture.classes(output)
    assertTrue(nodes.none { it.name == "app/Account\$Closed" }, "the indirectly serializable class is renamed")
    val exception = nodes.single { it.superName == "java/lang/IllegalStateException" }
    assertTrue(exception.fields.none { it.name == "serialVersionUID" })
    assertEquals("21/x", read(output, write(output)))
  }

  @Test fun disabledClassRenamingAlsoPreservesTheVersion() = check(config.copy(renameClasses = false,
    excludeRenaming = emptyList()))

  @Test fun assemblyPreservesTheVersionToo() {
    val input = DifferentialRun.compile(dir, sources)
    val output = dir.resolve("output.jar")
    AssemblySession(listOf(AssemblyModule("app", input, output, config)), config).run()
    assertEquals("21/x", read(output, write(input)))
    assertEquals("21/x", read(input, write(output)))
  }
}
