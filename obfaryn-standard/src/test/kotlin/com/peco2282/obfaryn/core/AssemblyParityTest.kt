package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.standard.AssemblyModule
import com.peco2282.obfaryn.standard.AssemblySession
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.ACC_PUBLIC
import org.objectweb.asm.Opcodes.ACC_STATIC
import org.objectweb.asm.Opcodes.ALOAD
import org.objectweb.asm.Opcodes.ARETURN
import org.objectweb.asm.Opcodes.ICONST_0
import org.objectweb.asm.Opcodes.INVOKESPECIAL
import org.objectweb.asm.Opcodes.IRETURN
import org.objectweb.asm.Opcodes.RETURN
import org.objectweb.asm.Opcodes.V1_8
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/**
 * The cross-artifact [AssemblySession] must resolve keep rules exactly as single-artifact
 * `obfuscate` does, and surface the same diagnostics -- the gaps the maturation closed. These tests
 * each assert a parity point that previously diverged silently: regex rename exclusions, keeping
 * non-application (bundled-library) classes from the global rename, honoring `@NoObfuscation`
 * members, and a per-artifact warnings channel carrying the reflection/service/resource diagnostics.
 */
class AssemblyParityTest {
  private val NO_OBF = "Lcom/peco2282/obfaryn/annotations/NoObfuscation;"

  private fun jar(path: Path, entries: Map<String, ByteArray>): Path {
    JarOutputStream(Files.newOutputStream(path)).use { out ->
      for ((name, data) in entries) { out.putNextEntry(JarEntry(name)); out.write(data); out.closeEntry() }
    }
    return path
  }

  private fun classFile(internalName: String, build: ClassWriter.() -> Unit = {}): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(V1_8, ACC_PUBLIC, internalName, null, "java/lang/Object", null)
    cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode(); visitVarInsn(ALOAD, 0)
      visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(RETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.build()
    cw.visitEnd()
    return cw.toByteArray()
  }

  private fun ClassWriter.intMethod(name: String, noObfuscation: Boolean = false) {
    visitMethod(ACC_PUBLIC or ACC_STATIC, name, "()I", null, null).apply {
      if (noObfuscation) visitAnnotation(NO_OBF, true).visitEnd()
      visitCode(); visitInsn(ICONST_0); visitInsn(IRETURN); visitMaxs(1, 0); visitEnd()
    }
  }

  private fun greet(cw: ClassWriter) = cw.visitMethod(ACC_PUBLIC or ACC_STATIC, "greet", "()Ljava/lang/String;", null, null).apply {
    visitCode(); visitLdcInsn("hi"); visitInsn(ARETURN); visitMaxs(1, 0); visitEnd()
  }

  private fun classEntries(jarPath: Path): Set<String> = JarFile(jarPath.toFile()).use { jar ->
    jar.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.toSet()
  }

  private fun methodNames(jarPath: Path): Set<String> = JarFile(jarPath.toFile()).use { jar ->
    jar.entries().asSequence().filter { it.name.endsWith(".class") }.flatMap { entry ->
      val node = ClassNode().also { jar.getInputStream(entry).use { s -> ClassReader(s).accept(it, 0) } }
      node.methods.map { it.name }
    }.toSet()
  }

  private val rename = ObfuscationConfig(renameClasses = true, renameMethods = true, renameFields = true, seed = 7)

  @Test fun regexRenameExclusionIsHonored(@TempDir dir: Path) {
    val apiIn = jar(dir.resolve("api.jar"), mapOf("api/Greeter.class" to classFile("api/Greeter") { greet(this) }))
    val appIn = jar(dir.resolve("app.jar"), mapOf("app/Main.class" to classFile("app/Main")))
    val apiOut = dir.resolve("api-out.jar"); val appOut = dir.resolve("app-out.jar")

    val result = AssemblySession(
      modules = listOf(
        AssemblyModule("api", apiIn, apiOut, ObfuscationConfig(applicationPackages = listOf("api"),
          platform = "generic", stringEncryption = false, numberObfuscation = false,
          excludeRenaming = listOf("api/Greeter"))),
        AssemblyModule("app", appIn, appOut, ObfuscationConfig(applicationPackages = listOf("app"),
          platform = "generic", stringEncryption = false, numberObfuscation = false)),
      ), renameConfig = rename,
    ).run()

    // excludeRenaming now reaches the shared keep set, so the class keeps its original name; before
    // the maturation the assembly path ignored it and the class would have been renamed away.
    assertTrue("api/Greeter.class" in classEntries(apiOut)) { "excludeRenaming must keep api/Greeter: ${classEntries(apiOut)}" }
    assertFalse(result.mapping.contains("api/Greeter -> ")) { "a kept class produces no rename line: ${result.mapping}" }
  }

  @Test fun nonApplicationClassesAreKeptFromTheGlobalRename(@TempDir dir: Path) {
    val input = jar(dir.resolve("in.jar"), mapOf(
      "app/Main.class" to classFile("app/Main"),      // application root -> renamed
      "lib/Helper.class" to classFile("lib/Helper"),  // bundled library, no app root -> kept
    ))
    val out = dir.resolve("out.jar")
    AssemblySession(
      modules = listOf(AssemblyModule("app", input, out,
        ObfuscationConfig(applicationPackages = listOf("app"), platform = "generic",
          stringEncryption = false, numberObfuscation = false))),
      renameConfig = rename,
    ).run()

    val entries = classEntries(out)
    assertTrue("lib/Helper.class" in entries) { "a non-application class must not be renamed: $entries" }
    assertFalse("app/Main.class" in entries) { "the application class should have been renamed: $entries" }
  }

  @Test fun noObfuscationMembersAreKept(@TempDir dir: Path) {
    val input = jar(dir.resolve("in.jar"), mapOf("app/Service.class" to classFile("app/Service") {
      intMethod("kept", noObfuscation = true)
      intMethod("other")
    }))
    val out = dir.resolve("out.jar")
    AssemblySession(
      modules = listOf(AssemblyModule("app", input, out,
        ObfuscationConfig(applicationPackages = listOf("app"), platform = "generic",
          stringEncryption = false, numberObfuscation = false))),
      renameConfig = rename,
    ).run()

    val methods = methodNames(out)
    assertTrue("kept" in methods) { "@NoObfuscation method must keep its name: $methods" }
    assertFalse("other" in methods) { "an unannotated method should have been renamed: $methods" }
  }

  @Test fun theMappingCarriesOneProvenanceSourcePerOutputArtifact(@TempDir dir: Path) {
    val apiIn = jar(dir.resolve("api.jar"), mapOf("api/Greeter.class" to classFile("api/Greeter") { greet(this) }))
    val appIn = jar(dir.resolve("app.jar"), mapOf("app/Main.class" to classFile("app/Main")))
    val apiOut = dir.resolve("api-out.jar"); val appOut = dir.resolve("app-out.jar")

    val result = AssemblySession(
      modules = listOf(
        AssemblyModule("api", apiIn, apiOut, ObfuscationConfig(applicationPackages = listOf("api"),
          platform = "generic", stringEncryption = false, numberObfuscation = false)),
        AssemblyModule("app", appIn, appOut, ObfuscationConfig(applicationPackages = listOf("app"),
          platform = "generic", stringEncryption = false, numberObfuscation = false)),
      ), renameConfig = rename,
    ).run()

    // One `# source <stableId> <digest>` line per output, so a later apply-mapping run can detect a
    // stale build of either artifact (parity with the single-artifact path's MappingSource stamp).
    val sources = result.mapping.lineSequence().filter { it.startsWith("# source ") }.toList()
    assertTrue(sources.any { it.startsWith("# source api ") }, "missing api provenance: $sources")
    assertTrue(sources.any { it.startsWith("# source app ") }, "missing app provenance: $sources")
  }

  @Test fun eachModulesTransformationReportIsWritten(@TempDir dir: Path) {
    val input = jar(dir.resolve("in.jar"), mapOf("app/Main.class" to classFile("app/Main") { intMethod("work") }))
    val out = dir.resolve("out.jar")
    val report = dir.resolve("app-report.json")
    AssemblySession(
      modules = listOf(AssemblyModule("app", input, out,
        ObfuscationConfig(applicationPackages = listOf("app"), platform = "generic",
          stringEncryption = false, numberObfuscation = false, transformationReport = report))),
      renameConfig = rename,
    ).run()

    assertTrue(Files.isRegularFile(report)) { "the module's transformationReport must be written" }
    assertTrue(String(Files.readAllBytes(report)).trimStart().startsWith("{")) { "report should be JSON" }
  }

  @Test fun warningsChannelCarriesServiceAndResourceDiagnostics(@TempDir dir: Path) {
    val input = jar(dir.resolve("in.jar"), mapOf(
      "app/Main.class" to classFile("app/Main"),          // renamed; named in plugin.yml -> resource warning
      "app/Listener.class" to classFile("app/Listener"),  // pinned by a service file -> service warning
      "META-INF/services/app.Api" to "app.Listener\n".toByteArray(),
      "plugin.yml" to "name: Demo\nmain: app.Main\n".toByteArray(),
    ))
    val out = dir.resolve("out.jar")
    val result = AssemblySession(
      modules = listOf(AssemblyModule("app", input, out,
        ObfuscationConfig(applicationPackages = listOf("app"), platform = "generic",
          stringEncryption = false, numberObfuscation = false))),
      renameConfig = rename,
    ).run()

    val warnings = result.warnings["app"].orEmpty()
    assertTrue(warnings.any { it.contains("plugin.yml") && it.contains("app.Main ->") }) {
      "the resource-reference diagnostic must reach the result: $warnings"
    }
    assertTrue(warnings.any { it.contains("Service registration") && it.contains("app/Listener") }) {
      "the kept-service diagnostic must reach the result: $warnings"
    }
  }
}
