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

class ConsistencyCheckCliTest {
  @TempDir lateinit var dir: Path

  private fun run(vararg args: String): Pair<Int, String> {
    val out = StringWriter()
    val status = runCli(arrayOf(*args), PrintWriter(out, true), PrintWriter(StringWriter(), true))
    return status to out.toString()
  }

  // --- Real apply-mapping pipeline: an API artifact and a consumer built against its mapping. ---

  private fun compile(name: String, source: String, classpath: Path? = null): Path {
    val src = dir.resolve("src-$name/${name}.java").also { Files.createDirectories(it.parent) }
    // Derive the file path from the declared package + class so javac is happy.
    val pkg = Regex("package ([\\w.]+);").find(source)?.groupValues?.get(1)?.replace('.', '/') ?: ""
    val cls = Regex("class (\\w+)").find(source)!!.groupValues[1]
    val file = dir.resolve("src-$name/$pkg/$cls.java").also { Files.createDirectories(it.parent) }
    file.writeText(source)
    val classes = dir.resolve("classes-$name").also { Files.createDirectories(it) }
    val args = buildList {
      add("--release"); add("8"); add("-d"); add(classes.toString())
      if (classpath != null) { add("-cp"); add(classpath.toString()) }
      add(file.toString())
    }
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, *args.toTypedArray()), "javac $name")
    return classes
  }

  private fun jarOf(jarName: String, classesDir: Path): Path {
    val jar = dir.resolve(jarName)
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      Files.walk(classesDir).filter { it.toString().endsWith(".class") }.forEach { cls ->
        out.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
        out.write(Files.readAllBytes(cls)); out.closeEntry()
      }
    }
    return jar
  }

  /** Obfuscate [input] to [outJar]/[outMap]; returns nothing, asserts success. */
  private fun obfuscate(input: Path, outJar: Path, outMap: Path, pkg: String, seed: Long, vararg extra: String) {
    val (status, _) = run(input.toString(), "-o", outJar.toString(), "--application-package", pkg,
      "--seed", seed.toString(), "--mapping", outMap.toString(), *extra)
    assertEquals(0, status, "obfuscate $input")
  }

  private fun apiAndConsumer(apiSeed: Long): Triple<Path, Path, Pair<Path, Path>> {
    val apiClasses = compile("api", "package api; public class Greeter { public String hello() { return \"hi\"; } }")
    val apiIn = jarOf("api-in.jar", apiClasses)
    val aJar = dir.resolve("api.jar"); val aMap = dir.resolve("api.map.txt")
    obfuscate(apiIn, aJar, aMap, "api", apiSeed)

    val appClasses = compile("app",
      "package app; public class App { public String greet() { return new api.Greeter().hello(); } }", apiClasses)
    val appIn = jarOf("app-in.jar", appClasses)
    val bJar = dir.resolve("app.jar"); val bMap = dir.resolve("app.map.txt")
    obfuscate(appIn, bJar, bMap, "app", 2, "--classpath", aJar.toString(), "--apply-mapping", aMap.toString())
    return Triple(aJar, aMap, bJar to bMap)
  }

  @Test fun consistentApplyMappingReleaseSetPasses() {
    val (aJar, aMap, b) = apiAndConsumer(apiSeed = 1)
    val (status, text) = run("consistency-check",
      "--artifact", "$aJar=$aMap", "--artifact", "${b.first}=${b.second}")
    assertEquals(0, status, text)
    assertTrue(text.contains("CONSISTENT"), text)
  }

  @Test fun detectsStaleMappingWhenDependencyIsRebuilt() {
    val (aJar, _, b) = apiAndConsumer(apiSeed = 1)
    // Rebuild the API to the same JAR path with a different seed: its bytes and obfuscated names
    // change, but the consumer still carries the first build's provenance and names.
    val apiIn = dir.resolve("api-in.jar")
    val rebuiltMap = dir.resolve("api2.map.txt")
    obfuscate(apiIn, aJar, rebuiltMap, "api", seed = 99)
    val (status, text) = run("consistency-check",
      "--artifact", "$aJar=$rebuiltMap", "--artifact", "${b.first}=${b.second}")
    assertEquals(1, status, text)
    assertTrue(text.contains("INCONSISTENT"), text)
    assertTrue(text.contains("stale") || text.contains("different versions"), text)
  }

  // --- Hand-built artifacts: direct reference-resolution coverage for check 3. ---

  private fun classJar(jarName: String, internalName: String, methods: List<Pair<String, String>>,
                       refs: List<Triple<String, String, String>>): Path {
    val writer = ClassWriter(0)
    writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null)
    writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode(); visitVarInsn(Opcodes.ALOAD, 0)
      visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(Opcodes.RETURN); visitMaxs(1, 1); visitEnd()
    }
    for ((name, desc) in methods) writer.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null).apply {
      visitCode(); visitInsn(Opcodes.ACONST_NULL); visitInsn(Opcodes.ARETURN); visitMaxs(1, 1); visitEnd()
    }
    if (refs.isNotEmpty()) writer.visitMethod(Opcodes.ACC_PUBLIC, "driver", "()V", null, null).apply {
      visitCode()
      for ((owner, name, desc) in refs) {
        visitInsn(Opcodes.ACONST_NULL)
        visitMethodInsn(Opcodes.INVOKEVIRTUAL, owner, name, desc, false)
        if (desc.endsWith(")V")) {} else visitInsn(Opcodes.POP)
      }
      visitInsn(Opcodes.RETURN); visitMaxs(10, 10); visitEnd()
    }
    writer.visitEnd()
    val jar = dir.resolve(jarName)
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      out.putNextEntry(JarEntry("$internalName.class")); out.write(writer.toByteArray()); out.closeEntry()
    }
    return jar
  }

  @Test fun flagsUnresolvedCrossArtifactReferenceButNotValidOrExternalOnes() {
    val emptyA = dir.resolve("a.map.txt").apply { writeText("") }
    val emptyB = dir.resolve("b.map.txt").apply { writeText("") }
    val aJar = classJar("a.jar", "pkg/A", methods = listOf("present" to "()Ljava/lang/String;"), refs = emptyList())

    // B references A.present (resolvable), A.toString (inherited from Object) and String.length
    // (external): none should be flagged.
    val okJar = classJar("b-ok.jar", "pkg/B", methods = emptyList(), refs = listOf(
      Triple("pkg/A", "present", "()Ljava/lang/String;"),
      Triple("pkg/A", "toString", "()Ljava/lang/String;"),
      Triple("java/lang/String", "length", "()I")))
    run("consistency-check", "--artifact", "$aJar=$emptyA", "--artifact", "$okJar=$emptyB").let { (status, text) ->
      assertEquals(0, status, text)
      assertTrue(text.contains("CONSISTENT"), text)
    }

    // B references A.absent, which A does not define and A's only supertype is Object: flagged.
    val badJar = classJar("b-bad.jar", "pkg/B", methods = emptyList(), refs = listOf(
      Triple("pkg/A", "absent", "()V")))
    run("consistency-check", "--artifact", "$aJar=$emptyA", "--artifact", "$badJar=$emptyB").let { (status, text) ->
      assertEquals(1, status, text)
      assertTrue(text.contains("INCONSISTENT"), text)
      assertTrue(text.contains("pkg/A.absent()V") && text.contains("does not define"), text)
    }
  }

  @Test fun jsonOutputReportsConsistencyAndFindings() {
    val emptyA = dir.resolve("a.map.txt").apply { writeText("") }
    val emptyB = dir.resolve("b.map.txt").apply { writeText("") }
    val aJar = classJar("a.jar", "pkg/A", methods = listOf("present" to "()V"), refs = emptyList())
    val badJar = classJar("b.jar", "pkg/B", methods = emptyList(), refs = listOf(Triple("pkg/A", "absent", "()V")))
    val (status, text) = run("consistency-check", "--json", "--artifact", "$aJar=$emptyA", "--artifact", "$badJar=$emptyB")
    assertEquals(1, status, text)
    assertTrue(text.trimStart().startsWith("{"), text)
    assertTrue(text.contains("\"consistent\":false"), text)
    assertTrue(text.contains("\"check\":3"), text)
  }

  @Test fun rejectsMalformedArtifactArgument() {
    val (status, _) = run("consistency-check", "--artifact", "no-equals-sign.jar")
    assertEquals(2, status)
  }
}
