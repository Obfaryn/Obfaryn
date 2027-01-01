package com.peco2282.obfaryn.cli

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.writeText

class AbiDiffCliTest {
  @TempDir lateinit var dir: Path

  private fun run(vararg args: String): Pair<Int, String> {
    val out = StringWriter()
    val status = runCli(arrayOf(*args), PrintWriter(out, true), PrintWriter(StringWriter(), true))
    return status to out.toString()
  }

  /** Compiles a single-class source and packs it into [jarName], returning the jar path. */
  private fun jarOf(jarName: String, source: String): Path {
    val label = jarName.removeSuffix(".jar")
    val srcDir = dir.resolve("$label-src/api")
    Files.createDirectories(srcDir)
    srcDir.resolve("Api.java").writeText(source)
    val classes = dir.resolve("$label-classes")
    Files.createDirectories(classes)
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "--release", "8", "-d", classes.toString(), srcDir.resolve("Api.java").toString()))
    val jar = dir.resolve(jarName)
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      out.putNextEntry(JarEntry("api/Api.class"))
      out.write(Files.readAllBytes(classes.resolve("api/Api.class")))
      out.closeEntry()
    }
    return jar
  }

  private val base = "package api;\n" +
    "public class Api {\n" +
    "  public int keep(int x) { return x + 1; }\n" +
    "  public String drop() { return \"g\"; }\n" +
    "  private int hidden() { return 0; }\n" +
    "}\n"

  @Test fun reportsRemovedPublicMemberAsBreaking() {
    val old = jarOf("old.jar", base)
    val new = jarOf("new.jar", "package api;\n" +
      "public class Api {\n" +
      "  public int keep(int x) { return x + 1; }\n" +
      "  public long extra() { return 2L; }\n" +
      "}\n")
    val (status, text) = run("abi-diff", "--old", old.toString(), new.toString())
    assertEquals(1, status, text) // breaking -> non-zero exit for CI gating
    assertTrue(text.contains("BREAKING"), text)
    assertTrue(Regex("(?s)Removed.*drop").containsMatchIn(text), text)
    // The private method was never part of the surface, so dropping its sibling must not flag it.
    assertFalse(text.contains("hidden"), text)
    // The new public method is reported as a compatible addition, not a break.
    assertTrue(Regex("(?s)Added.*extra").containsMatchIn(text), text)
  }

  @Test fun detectsAChangedDescriptorAsBreaking() {
    val old = jarOf("old2.jar", base)
    val new = jarOf("new2.jar", "package api;\n" +
      "public class Api {\n" +
      "  public int keep(long x) { return (int) x; }\n" + // keep(int) -> keep(long)
      "  public String drop() { return \"g\"; }\n" +
      "}\n")
    val (status, text) = run("abi-diff", "--old", old.toString(), new.toString())
    assertEquals(1, status, text)
    assertTrue(text.contains("Changed signature"), text)
    assertTrue(Regex("""keep\s*:\s*\(I\)I\s*->\s*\(J\)I""").containsMatchIn(text), text)
  }

  @Test fun reportsReducedVisibilityAsBreakingAccessChange() {
    // keep(int) stays under the same name/descriptor but drops from public to protected: a consumer
    // calling it from outside the package loses access, yet the name/descriptor key is unchanged, so
    // only the access-flag comparison can catch it.
    val old = jarOf("acc-old.jar", base)
    val new = jarOf("acc-new.jar", "package api;\n" +
      "public class Api {\n" +
      "  protected int keep(int x) { return x + 1; }\n" +
      "  public String drop() { return \"g\"; }\n" +
      "}\n")
    val (status, text) = run("abi-diff", "--old", old.toString(), new.toString())
    assertEquals(1, status, text)
    assertTrue(text.contains("Changed access"), text)
    assertTrue(Regex("(?s)Changed access.*keep.*public -> protected").containsMatchIn(text), text)
  }

  @Test fun reportsNewlyFinalClassAsBreakingAccessChange() {
    val old = jarOf("fin-old.jar", base)
    val new = jarOf("fin-new.jar", base.replace("public class Api", "public final class Api"))
    val (status, text) = run("abi-diff", "--old", old.toString(), "--json", new.toString())
    assertEquals(1, status, text)
    assertTrue(text.contains("\"breaking\":true"), text)
    assertTrue(text.contains("\"accessChanges\""), text)
    assertTrue(text.contains("now final"), text)
  }

  @Test fun wideningVisibilityIsNotBreaking() {
    // protected -> public is a compatible WIDENING: it must not be reported as a break.
    val restricted = "package api;\n" +
      "public class Api {\n" +
      "  protected int keep(int x) { return x + 1; }\n" +
      "  public String drop() { return \"g\"; }\n" +
      "}\n"
    val old = jarOf("wid-old.jar", restricted)
    val new = jarOf("wid-new.jar", base) // keep() becomes public
    val (status, text) = run("abi-diff", "--old", old.toString(), new.toString())
    assertEquals(0, status, text)
    assertFalse(text.contains("Changed access"), text)
  }

  @Test fun identicalSurfaceIsCompatible() {
    val old = jarOf("same-a.jar", base)
    val new = jarOf("same-b.jar", base)
    val (status, text) = run("abi-diff", "--old", old.toString(), new.toString())
    assertEquals(0, status, text)
    assertTrue(text.contains("No public API changes"), text)
  }

  @Test fun emitsJsonWithBreakingFlag() {
    val old = jarOf("j-old.jar", base)
    val new = jarOf("j-new.jar", "package api;\n" +
      "public class Api {\n" +
      "  public int keep(int x) { return x + 1; }\n" +
      "}\n")
    val (status, text) = run("abi-diff", "--old", old.toString(), "--json", new.toString())
    assertEquals(1, status, text)
    assertTrue(text.trimStart().startsWith("{"), text)
    assertTrue(text.contains("\"breaking\":true"), text)
    assertTrue(text.contains("\"name\":\"drop\""), text)
  }

  /** Compiles [source] (referencing api.Api) against [againstClasses] and packs it into [jarName]. */
  private fun consumerJar(jarName: String, againstClasses: Path, source: String): Path {
    val label = jarName.removeSuffix(".jar")
    val srcDir = dir.resolve("$label-src/con"); Files.createDirectories(srcDir)
    srcDir.resolve("Con.java").writeText(source)
    val classes = dir.resolve("$label-classes"); Files.createDirectories(classes)
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "--release", "8", "-cp", againstClasses.toString(), "-d", classes.toString(),
      srcDir.resolve("Con.java").toString()))
    val jar = dir.resolve(jarName)
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      out.putNextEntry(JarEntry("con/Con.class"))
      out.write(Files.readAllBytes(classes.resolve("con/Con.class")))
      out.closeEntry()
    }
    return jar
  }

  @Test fun consumerImpactFlagsOnlyReferencesToRemovedMembers() {
    val old = jarOf("c-old.jar", base) // keep(int), drop()
    val new = jarOf("c-new.jar", "package api;\n" +
      "public class Api {\n" +
      "  public int keep(int x) { return x + 1; }\n" + // drop() removed, keep() stays
      "}\n")
    // Consumer compiled against OLD, using both keep() (survives) and drop() (removed in new).
    val consumer = consumerJar("c-con.jar", dir.resolve("c-old-classes"), "package con;\n" +
      "public class Con {\n" +
      "  public static int use() { api.Api a = new api.Api(); return a.keep(1) + a.drop().length(); }\n" +
      "}\n")

    val (status, text) = run("abi-diff", "--old", old.toString(), "--consumer", consumer.toString(), new.toString())
    assertEquals(1, status, text) // exit still gates on the producer surface (drop removed)
    assertTrue(text.contains("Consumer impact"), text)
    // The drop() call site is flagged as a break...
    assertTrue(Regex("(?s)con/Con#use.*drop.*removed/changed method").containsMatchIn(text), text)
    // ...but the surviving keep() reference is not.
    assertFalse(Regex("->\\s*api/Api#keep").containsMatchIn(text), text)

    val (_, jsonText) = run("abi-diff", "--old", old.toString(), "--consumer", consumer.toString(), "--json", new.toString())
    assertTrue(jsonText.contains("\"consumers\":[{"), jsonText)
    assertTrue(jsonText.contains("\"member\":\"api/Api#drop()Ljava/lang/String;\""), jsonText)
  }

  /** Bytecode for a public, final class [internalName]. When [enclosingOwner] is non-null the class
   * carries an EnclosingMethod attribute (as every local/anonymous class does), making it a
   * method-local compiler artifact rather than a nameable API type. */
  private fun classBytes(internalName: String, enclosingOwner: String?): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER,
      internalName, null, "java/lang/Object", null)
    if (enclosingOwner != null) cw.visitOuterClass(enclosingOwner, "build", "()V")
    cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode(); visitVarInsn(Opcodes.ALOAD, 0)
      visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(Opcodes.RETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.visitMethod(Opcodes.ACC_PUBLIC, "getX", "()I", null, null).apply {
      visitCode(); visitInsn(Opcodes.ICONST_0); visitInsn(Opcodes.IRETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.visitEnd()
    return cw.toByteArray()
  }

  private fun jarOfClasses(jarName: String, classes: Map<String, ByteArray>): Path {
    val jar = dir.resolve(jarName)
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      classes.forEach { (internalName, bytes) ->
        out.putNextEntry(JarEntry("$internalName.class"))
        out.write(bytes)
        out.closeEntry()
      }
    }
    return jar
  }

  @Test fun anonymousClassOrdinalShiftIsNotBreaking() {
    // A public anonymous object (Kotlin `object : Iface {}` compiles to a public, non-synthetic class
    // with an EnclosingMethod attribute) carries a lexical ordinal in its name. Adding unrelated code
    // to the enclosing method shifts that ordinal (api/Api$build$1 -> api/Api$build$4) without
    // changing any contract a consumer can name in source. The gate must not treat that as a break.
    val owner = "api/Api"
    val old = jarOfClasses("anon-old.jar", mapOf(
      owner to classBytes(owner, null),
      "api/Api\$build\$1" to classBytes("api/Api\$build\$1", owner)))
    val new = jarOfClasses("anon-new.jar", mapOf(
      owner to classBytes(owner, null),
      "api/Api\$build\$4" to classBytes("api/Api\$build\$4", owner)))
    val (status, text) = run("abi-diff", "--old", old.toString(), new.toString())
    assertEquals(0, status, text)
    assertTrue(text.contains("No public API changes"), text)
    assertFalse(text.contains("build\$1"), text)
    assertFalse(text.contains("build\$4"), text)
  }

  /** Compiles several producer sources into a classes dir and packs their .class files into [jarName]. */
  private fun producerJar(jarName: String, classesDirName: String, sources: Map<String, String>): Pair<Path, Path> {
    val srcDir = dir.resolve("$classesDirName-src/api"); Files.createDirectories(srcDir)
    val files = sources.map { (simpleName, src) ->
      srcDir.resolve("$simpleName.java").apply { writeText(src) }.toString()
    }
    val classes = dir.resolve(classesDirName); Files.createDirectories(classes)
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "--release", "8", "-d", classes.toString(), *files.toTypedArray()))
    val jar = dir.resolve(jarName)
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      sources.keys.forEach { simpleName ->
        out.putNextEntry(JarEntry("api/$simpleName.class"))
        out.write(Files.readAllBytes(classes.resolve("api/$simpleName.class")))
        out.closeEntry()
      }
    }
    return jar to classes
  }

  @Test fun consumerImpactFollowsInheritedMemberToItsDeclaringClass() {
    // PV-8f0f795e: a consumer calls an inherited member through the subclass (javac records the static
    // receiver Sub as the instruction owner), but the member is declared in — and removed from — Base.
    // Matching the owner literally would miss it ("Sub#foo" is never a broken key); resolving up the
    // old hierarchy to api/Base#foo catches the real NoSuchMethodError at that call site.
    val (old, oldClasses) = producerJar("inh-old.jar", "inh-old-classes", mapOf(
      "Base" to "package api;\npublic class Base { public int foo() { return 1; } public int keep() { return 2; } }\n",
      "Sub" to "package api;\npublic class Sub extends Base { }\n"))
    val (new, _) = producerJar("inh-new.jar", "inh-new-classes", mapOf(
      "Base" to "package api;\npublic class Base { public int keep() { return 2; } }\n", // foo() removed
      "Sub" to "package api;\npublic class Sub extends Base { }\n"))
    val consumer = consumerJar("inh-con.jar", oldClasses, "package con;\n" +
      "public class Con { public static int use() { return new api.Sub().foo() + new api.Sub().keep(); } }\n")

    val (status, text) = run("abi-diff", "--old", old.toString(), "--consumer", consumer.toString(), new.toString())
    assertEquals(1, status, text) // producer surface lost Base#foo
    // The inherited foo() call site is attributed to its declaring class, not the subclass owner.
    assertTrue(Regex("(?s)con/Con#use.*api/Base#foo\\(\\)I.*removed/changed method").containsMatchIn(text), text)
    assertFalse(text.contains("api/Sub#foo"), text) // not reported under the subclass owner
    // The surviving inherited keep() (also resolved through Sub) is not flagged.
    assertFalse(Regex("->\\s*api/Base#keep").containsMatchIn(text), text)
  }

  @Test fun consumerWithNoBrokenReferencesIsReportedCompatible() {
    val old = jarOf("cc-old.jar", base)
    val new = jarOf("cc-new.jar", "package api;\n" +
      "public class Api {\n" +
      "  public int keep(int x) { return x + 1; }\n" +
      "}\n")
    val consumer = consumerJar("cc-con.jar", dir.resolve("cc-old-classes"), "package con;\n" +
      "public class Con { public static int use() { return new api.Api().keep(5); } }\n")
    val (status, text) = run("abi-diff", "--old", old.toString(), "--consumer", consumer.toString(), new.toString())
    assertEquals(1, status, text) // producer still breaking (drop removed), but this consumer is clean
    assertTrue(Regex("(?s)Consumer impact.*cc-con\\.jar: no references").containsMatchIn(text), text)
  }
}
