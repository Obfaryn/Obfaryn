package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.standard.AssemblyModule
import com.peco2282.obfaryn.standard.AssemblySession
import com.peco2282.obfaryn.standard.RecordingPackageState
import com.peco2282.obfaryn.core.transformer.VirtualizationSelectionMode
import kotlin.metadata.jvm.KotlinModuleMetadata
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

class AssemblySessionTest {
  private val apiToken = "APIKEY-PLAINTEXT-VALUE"
  private val appSecret = "SECRET-TOKEN-VALUE-XYZ"

  /** api/Greeter: greet() -> "hi", apiToken() -> a plaintext literal. */
  private fun greeterBytes(): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(V1_8, ACC_PUBLIC, "api/Greeter", null, "java/lang/Object", null)
    cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode(); visitVarInsn(ALOAD, 0); visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(RETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.visitMethod(ACC_PUBLIC, "greet", "()Ljava/lang/String;", null, null).apply {
      visitCode(); visitLdcInsn("hi"); visitInsn(ARETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.visitMethod(ACC_PUBLIC, "apiToken", "()Ljava/lang/String;", null, null).apply {
      visitCode(); visitLdcInsn(apiToken); visitInsn(ARETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.visitEnd()
    return cw.toByteArray()
  }

  /** app/Main: run() -> new Greeter().greet(); secret() -> a literal that app-side encryption hides. */
  private fun mainBytes(): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(V1_8, ACC_PUBLIC, "app/Main", null, "java/lang/Object", null)
    cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode(); visitVarInsn(ALOAD, 0); visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(RETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.visitMethod(ACC_PUBLIC or ACC_STATIC, "run", "()Ljava/lang/String;", null, null).apply {
      visitCode()
      visitTypeInsn(NEW, "api/Greeter"); visitInsn(DUP)
      visitMethodInsn(INVOKESPECIAL, "api/Greeter", "<init>", "()V", false)
      visitMethodInsn(INVOKEVIRTUAL, "api/Greeter", "greet", "()Ljava/lang/String;", false)
      visitInsn(ARETURN); visitMaxs(2, 0); visitEnd()
    }
    cw.visitMethod(ACC_PUBLIC or ACC_STATIC, "secret", "()Ljava/lang/String;", null, null).apply {
      visitCode(); visitLdcInsn(appSecret); visitInsn(ARETURN); visitMaxs(1, 0); visitEnd()
    }
    cw.visitEnd()
    return cw.toByteArray()
  }

  /** app/Holder: secret() -> a plaintext literal, with no external references (verifies standalone). */
  private fun holderBytes(): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(V1_8, ACC_PUBLIC, "app/Holder", null, "java/lang/Object", null)
    cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode(); visitVarInsn(ALOAD, 0); visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(RETURN); visitMaxs(1, 1); visitEnd()
    }
    cw.visitMethod(ACC_PUBLIC or ACC_STATIC, "secret", "()Ljava/lang/String;", null, null).apply {
      visitCode(); visitLdcInsn(appSecret); visitInsn(ARETURN); visitMaxs(1, 0); visitEnd()
    }
    cw.visitEnd()
    return cw.toByteArray()
  }

  private fun jar(path: Path, entries: Map<String, ByteArray>): Path {
    JarOutputStream(Files.newOutputStream(path)).use { out ->
      for ((name, data) in entries) {
        out.putNextEntry(JarEntry(name)); out.write(data); out.closeEntry()
      }
    }
    return path
  }

  private fun decompressedClasses(jarPath: Path): String = JarFile(jarPath.toFile()).use { jar ->
    buildString {
      for (entry in jar.entries()) if (entry.name.endsWith(".class")) {
        append(String(jar.getInputStream(entry).readBytes(), Charsets.ISO_8859_1))
      }
    }
  }

  private fun classNewName(mapping: String, original: String): String =
    mapping.lineSequence().first { it.startsWith("$original -> ") }.substringAfterLast("-> ").trim()

  private fun methodNewName(mapping: String, prefix: String): String =
    mapping.lineSequence().first { it.trim().startsWith(prefix) }.substringAfterLast("-> ").trim()

  @Test fun apiRenameIsFollowedByConsumerAndPerArtifactBodySettingsApply(@TempDir dir: Path) {
    val apiIn = jar(dir.resolve("api-in.jar"), mapOf("api/Greeter.class" to greeterBytes()))
    val appIn = jar(dir.resolve("app-in.jar"), mapOf("app/Main.class" to mainBytes()))
    val apiOut = dir.resolve("api-out.jar")
    val appOut = dir.resolve("app-out.jar")

    val result = AssemblySession(
      modules = listOf(
        // api keeps its literals plaintext; app encrypts its own.
        AssemblyModule("api", apiIn, apiOut, ObfuscationConfig(
          applicationPackages = listOf("api"), stringEncryption = false, numberObfuscation = false,
          verifyOutput = true, seed = 1)),
        AssemblyModule("app", appIn, appOut, ObfuscationConfig(
          applicationPackages = listOf("app"), stringEncryption = true, numberObfuscation = false,
          verifyOutput = true, seed = 2)),
      ),
      renameConfig = ObfuscationConfig(
        renameClasses = true, renameMethods = true, renameFields = true, seed = 7),
    ).run()

    assertEquals(setOf("api", "app"), result.outputs.keys)
    assertTrue(Files.isRegularFile(apiOut) && Files.isRegularFile(appOut))

    // The API class was actually renamed, and the single mapping covers both artifacts.
    val greeterNew = classNewName(result.mapping, "api/Greeter")
    assertNotEquals("api/Greeter", greeterNew) { "the internal API class must be renamed" }
    assertTrue(result.mapping.contains("app/Main -> ")) { "the one mapping covers every artifact" }

    // Load BOTH output JARs together (originals are not on this classpath) and run the consumer.
    // Parent = bootstrap only, so the original (pre-obfuscation) classes on the test classpath are
    // invisible; the consumer must resolve the API through the renamed sibling JAR.
    URLClassLoader(arrayOf(apiOut.toUri().toURL(), appOut.toUri().toURL()), null).use { loader ->
      val mainNew = classNewName(result.mapping, "app/Main").replace('/', '.')
      val runNew = methodNewName(result.mapping, "app/Main.run()")
      val produced = loader.loadClass(mainNew).getMethod(runNew).invoke(null)
      assertEquals("hi", produced) { "the consumer's cross-artifact reference followed the rename and still runs" }
    }

    // Per-artifact body settings: app encrypted its literal, api left its own plaintext.
    // Scan the DECOMPRESSED class bytes (the JAR itself is DEFLATE-compressed).
    assertTrue(decompressedClasses(apiOut).contains(apiToken)) {
      "api kept its string literal (encryption off for that artifact)"
    }
    assertFalse(decompressedClasses(appOut).contains(appSecret)) {
      "app encrypted its string literal (encryption on for that artifact)"
    }
  }

  @Test fun perArtifactPackageSelectionAndAfterWriteApply(@TempDir dir: Path) {
    RecordingPackageState.reset()
    val appIn = jar(dir.resolve("app-in.jar"), mapOf("app/Holder.class" to holderBytes()))

    // Baseline: the standard recipe runs, encrypting the literal and recording body passes.
    val appOut = dir.resolve("app-out.jar")
    val baseline = AssemblySession(
      listOf(AssemblyModule("app", appIn, appOut, ObfuscationConfig(applicationPackages = listOf("app"), seed = 3))),
      ObfuscationConfig(renameClasses = true, renameMethods = true, renameFields = true, seed = 7),
    ).run()
    assertFalse(decompressedClasses(appOut).contains(appSecret)) { "the standard recipe encrypted the literal" }
    assertTrue(baseline.reports.getValue("app").isNotEmpty()) { "the standard recipe ran body passes" }
    assertTrue(RecordingPackageState.afterWrites.isEmpty()) { "the recorder was not selected for the baseline" }

    // Opt out of the standard recipe and select only the provider-supplied recorder: no body passes
    // run (literal stays plaintext), and the recorder's afterWrite sees the finished output JAR.
    val appOut2 = dir.resolve("app-out2.jar")
    val selected = AssemblySession(
      listOf(AssemblyModule("app", appIn, appOut2, ObfuscationConfig(applicationPackages = listOf("app"), seed = 3),
        packageIds = listOf("test-recorder"), noDefaultPackage = true)),
      ObfuscationConfig(renameClasses = false, renameMethods = false, renameFields = false, seed = 7),
    ).run()
    assertTrue(decompressedClasses(appOut2).contains(appSecret)) { "no standard recipe -> the literal is left plaintext" }
    assertTrue(selected.reports.getValue("app").isEmpty()) { "--no-default-package registered no body passes" }
    assertEquals(listOf(appOut2), RecordingPackageState.afterWrites) { "afterWrite ran once on the finished output" }
  }

  private fun twoModules(
    dir: Path, apiOut: Path, appOut: Path, packageIds: List<String> = emptyList(),
    mapping: Path? = null, apiReport: Path? = null,
  ): AssemblySession {
    val apiIn = jar(dir.resolve("api-in.jar"), mapOf("api/Greeter.class" to greeterBytes()))
    val appIn = jar(dir.resolve("app-in.jar"), mapOf("app/Main.class" to mainBytes()))
    return AssemblySession(
      listOf(
        AssemblyModule("api", apiIn, apiOut, ObfuscationConfig(applicationPackages = listOf("api"), seed = 1, transformationReport = apiReport),
          packageIds = packageIds),
        AssemblyModule("app", appIn, appOut, ObfuscationConfig(applicationPackages = listOf("app"), seed = 2),
          packageIds = packageIds),
      ),
      ObfuscationConfig(renameClasses = true, renameMethods = true, renameFields = true, seed = 7),
      mapping,
    )
  }

  private fun leftovers(dir: Path): List<String> =
    Files.list(dir).use { stream ->
      stream.map { p -> p.fileName.toString() }.filter { n -> n.startsWith(".obfaryn-") }
        .collect(java.util.stream.Collectors.toList<String>())
    }

  @Test fun failedStagingKeepsPreviousOutputsAndLeavesNoTemporaryFiles(@TempDir dir: Path) {
    val apiOut = dir.resolve("api-out.jar")
    Files.write(apiOut, "previous api".toByteArray())
    val blocker = dir.resolve("blocker")
    Files.write(blocker, "a file, not a directory".toByteArray())
    // The second destination's parent is a regular file, so staging it fails after the first is staged.
    assertThrows(Exception::class.java) { twoModules(dir, apiOut, blocker.resolve("app-out.jar")).run() }
    assertEquals("previous api", String(Files.readAllBytes(apiOut))) { "an existing output must survive a failed run" }
    assertEquals(emptyList<String>(), leftovers(dir))
  }

  @Test fun failedAfterWriteRestoresEveryPreviousOutput(@TempDir dir: Path) {
    RecordingPackageState.reset()
    val apiOut = dir.resolve("api-out.jar")
    val appOut = dir.resolve("app-out.jar")
    Files.write(apiOut, "previous api".toByteArray())
    RecordingPackageState.failAfterWrite = true
    try {
      assertThrows(IllegalStateException::class.java) {
        twoModules(dir, apiOut, appOut, listOf("test-recorder")).run()
      }
    } finally {
      RecordingPackageState.reset()
    }
    assertEquals("previous api", String(Files.readAllBytes(apiOut))) { "published JARs are rolled back to the previous file" }
    assertFalse(Files.exists(appOut)) { "a destination that did not exist before is removed again" }
    assertEquals(emptyList<String>(), leftovers(dir))
  }

  @Test fun successfulRunReplacesPreviousOutputsWithoutLeftovers(@TempDir dir: Path) {
    val apiOut = dir.resolve("api-out.jar")
    val appOut = dir.resolve("app-out.jar")
    Files.write(apiOut, "previous api".toByteArray())
    twoModules(dir, apiOut, appOut).run()
    assertTrue(JarFile(apiOut.toFile()).use { it.entries().hasMoreElements() }) { "the previous file was replaced by a JAR" }
    assertTrue(Files.isRegularFile(appOut))
    assertEquals(emptyList<String>(), leftovers(dir))
  }

  @Test fun mappingAndReportArePublishedWithTheJars(@TempDir dir: Path) {
    val mapping = dir.resolve("out/assembly.mapping.txt")
    val report = dir.resolve("out/api-report.json")
    val result = twoModules(dir, dir.resolve("api-out.jar"), dir.resolve("app-out.jar"),
      mapping = mapping, apiReport = report).run()
    assertEquals(result.mapping, String(Files.readAllBytes(mapping))) { "the published mapping is the returned one" }
    assertTrue(Files.isRegularFile(report))
    assertEquals(emptyList<String>(), leftovers(dir))
    assertEquals(emptyList<String>(), leftovers(dir.resolve("out")))
  }

  @Test fun failedRunLeavesNoNewMappingOrReportAndKeepsOldOnes(@TempDir dir: Path) {
    RecordingPackageState.reset()
    val mapping = dir.resolve("assembly.mapping.txt")
    val report = dir.resolve("api-report.json")
    Files.write(mapping, "old mapping".toByteArray())
    RecordingPackageState.failAfterWrite = true
    try {
      assertThrows(IllegalStateException::class.java) {
        twoModules(dir, dir.resolve("api-out.jar"), dir.resolve("app-out.jar"), listOf("test-recorder"),
          mapping, report).run()
      }
    } finally {
      RecordingPackageState.reset()
    }
    assertEquals("old mapping", String(Files.readAllBytes(mapping)))
    assertFalse(Files.exists(report)) { "a report from a failed run is not left behind" }
    assertFalse(Files.exists(dir.resolve("api-out.jar")))
    assertEquals(emptyList<String>(), leftovers(dir))
  }

  @Test fun mappingDestinationMustNotCollideWithAnOutput(@TempDir dir: Path) {
    val out = dir.resolve("api-out.jar")
    assertThrows(IllegalArgumentException::class.java) {
      twoModules(dir, out, dir.resolve("app-out.jar"), mapping = out).run()
    }
  }

  @Test fun protectInputRejectsOverwritingAnArtifactOutput(@TempDir dir: Path) {
    RecordingPackageState.reset()
    val appIn = jar(dir.resolve("app-in.jar"), mapOf("app/Holder.class" to holderBytes()))
    val appOut = dir.resolve("app-out.jar")
    // The selected package declares a protected input that collides with an artifact's output.
    RecordingPackageState.protectInputPath = appOut
    val failure = assertThrows(IllegalArgumentException::class.java) {
      AssemblySession(listOf(AssemblyModule("app", appIn, appOut,
        ObfuscationConfig(applicationPackages = listOf("app")),
        packageIds = listOf("test-recorder"), noDefaultPackage = true))).run()
    }
    assertTrue(failure.message!!.contains("must not be overwritten")) { "protectInput guarded the output destination" }
    RecordingPackageState.reset()
  }

  @Test fun duplicateClassAcrossArtifactsIsRejected(@TempDir dir: Path) {
    val one = jar(dir.resolve("one.jar"), mapOf("api/Greeter.class" to greeterBytes()))
    val two = jar(dir.resolve("two.jar"), mapOf("api/Greeter.class" to greeterBytes()))
    val failure = assertThrows(IllegalArgumentException::class.java) {
      AssemblySession(listOf(
        AssemblyModule("one", one, dir.resolve("one-out.jar")),
        AssemblyModule("two", two, dir.resolve("two-out.jar")),
      )).run()
    }
    assertTrue(failure.message!!.contains("api/Greeter"))
  }
  @Test fun kotlinModuleFileFollowsTheGlobalRenameOfItsArtifact(@TempDir dir: Path) {
    val names = listOf("Model", "Model\$Nested", "Model\$Nested\$Deep", "Model\$Inner", "Model\$Snapshot",
      "Model\$Companion", "NamedCompanion", "NamedCompanion\$Child", "NamedCompanion\$a",
      "Leaf", "Outcome", "Outcome\$Success",
      "ModelKt", "Operations", "Operations__FirstKt", "Operations__SecondKt")
      .map { "fixture/relocation/$it" }
    val modulePath = "META-INF/com.peco2282.obfaryn_obfaryn-standard_test.kotlin_module"
    fun resource(path: String) = javaClass.classLoader.getResourceAsStream(path)!!.use { it.readBytes() }
    val ktIn = jar(dir.resolve("kt-in.jar"),
      names.associate { "$it.class" to resource("$it.class") } + (modulePath to resource(modulePath)))
    val apiIn = jar(dir.resolve("api-in.jar"), mapOf("api/Greeter.class" to greeterBytes()))
    val ktOut = dir.resolve("kt-out.jar")

    val result = AssemblySession(
      modules = listOf(
        AssemblyModule("kt", ktIn, ktOut, ObfuscationConfig(
          applicationPackages = listOf("fixture"), stringEncryption = false, numberObfuscation = false, seed = 1)),
        AssemblyModule("api", apiIn, dir.resolve("api-out.jar"), ObfuscationConfig(
          applicationPackages = listOf("api"), stringEncryption = false, numberObfuscation = false, seed = 2)),
      ),
      renameConfig = ObfuscationConfig(renameClasses = true, renameMethods = false, renameFields = false, seed = 7),
    ).run()

    val facade = classNewName(result.mapping, "fixture/relocation/ModelKt")
    assertNotEquals("fixture/relocation/ModelKt", facade)
    val written = JarFile(ktOut.toFile()).use { jar -> jar.getInputStream(jar.getJarEntry(modulePath)).readBytes() }
    val parts = KotlinModuleMetadata.read(written).kmModule.packageParts.values.flatMap { it.fileFacades }
    assertTrue(facade in parts) { "kotlin_module lists the renamed facade $facade, found $parts" }
    assertFalse("fixture/relocation/ModelKt" in parts)
  }
  @Test fun versionedClassReferringToAnotherArtifactsRenamedClassIsRefused(@TempDir dir: Path) {
    val apiIn = jar(dir.resolve("api-in.jar"), mapOf("api/Greeter.class" to greeterBytes()))
    // app's Main is placed under META-INF/versions/9: it is preserved verbatim and names api/Greeter.
    val appIn = jar(dir.resolve("app-in.jar"), mapOf(
      "app/Holder.class" to holderBytes(), "META-INF/versions/9/app/Main.class" to mainBytes()))
    val failure = assertThrows(IllegalArgumentException::class.java) {
      AssemblySession(
        modules = listOf(
          AssemblyModule("api", apiIn, dir.resolve("api-out.jar"), ObfuscationConfig(applicationPackages = listOf("api"), seed = 1)),
          AssemblyModule("app", appIn, dir.resolve("app-out.jar"), ObfuscationConfig(applicationPackages = listOf("app"), seed = 2)),
        ),
        renameConfig = ObfuscationConfig(renameClasses = true, renameMethods = true, renameFields = true, seed = 7),
      ).run()
    }
    assertTrue(failure.message!!.contains("app") && failure.message!!.contains("Multi-Release") ||
      failure.message!!.contains("Versioned class")) { failure.message!! }
    assertFalse(Files.exists(dir.resolve("api-out.jar"))) { "a refused run publishes nothing" }
  }

  @Test fun versionedClassesAreAcceptedWhenTheyAvoidEveryApplicationRoot(@TempDir dir: Path) {
    val apiIn = jar(dir.resolve("api-in.jar"), mapOf("api/Greeter.class" to greeterBytes(),
      "META-INF/versions/9/other/Plain.class" to ClassWriter(0).apply {
        visit(V9, ACC_PUBLIC, "other/Plain", null, "java/lang/Object", null); visitEnd() }.toByteArray()))
    val result = AssemblySession(
      modules = listOf(AssemblyModule("api", apiIn, dir.resolve("api-out.jar"), ObfuscationConfig(applicationPackages = listOf("api"), seed = 1))),
      renameConfig = ObfuscationConfig(renameClasses = true, seed = 7),
    ).run()
    assertTrue(result.warnings.getValue("api").any { it.contains("Multi-Release") }) { result.warnings.toString() }
  }
  private fun literalHolder(name: String, literal: String): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(V1_8, ACC_PUBLIC, name, null, "java/lang/Object", null)
    cw.visitMethod(ACC_PUBLIC or ACC_STATIC, "secret", "()Ljava/lang/String;", null, null).apply {
      visitCode(); visitLdcInsn(literal); visitInsn(ARETURN); visitMaxs(1, 0); visitEnd()
    }
    cw.visitEnd()
    return cw.toByteArray()
  }

  @Test fun strongProtectionLeavesClassesOutsideTheApplicationRootsUntransformed(@TempDir dir: Path) {
    val bundled = "BUNDLED-LIBRARY-LITERAL"
    val appIn = jar(dir.resolve("app-in.jar"), mapOf(
      "app/Holder.class" to literalHolder("app/Holder", appSecret),
      "lib/Bundled.class" to literalHolder("lib/Bundled", bundled)))
    val appOut = dir.resolve("app-out.jar")
    AssemblySession(
      modules = listOf(AssemblyModule("app", appIn, appOut, ObfuscationConfig(
        applicationPackages = listOf("app"), protectionLevel = ProtectionLevel.STRONG, stringEncryption = true, seed = 1))),
      renameConfig = ObfuscationConfig(renameClasses = true, renameMethods = true, renameFields = true, seed = 7),
    ).run()
    val classes = decompressedClasses(appOut)
    assertFalse(classes.contains(appSecret)) { "the application class's literal is encrypted" }
    assertTrue(classes.contains(bundled)) { "a bundled class outside the application roots keeps its body, as in a single run" }
  }

  @Test fun strongProtectionWithoutAnyApplicationRootIsRejectedBeforeAnyWork(@TempDir dir: Path) {
    val appIn = jar(dir.resolve("app-in.jar"), mapOf("app/Holder.class" to holderBytes()))
    val failure = assertThrows(IllegalArgumentException::class.java) {
      AssemblySession(
        modules = listOf(AssemblyModule("app", appIn, dir.resolve("app-out.jar"), ObfuscationConfig(
          protectionLevel = ProtectionLevel.STRONG, seed = 1))),
        renameConfig = ObfuscationConfig(renameClasses = true, seed = 7),
      ).run()
    }
    assertTrue(failure.message!!.contains("require application scope")) { failure.message!! }
    assertTrue(failure.message!!.contains("Artifact 'app'")) { "names the artifact: ${failure.message}" }
    assertFalse(Files.exists(dir.resolve("app-out.jar")))
  }
  @Test fun invalidPackageFlatteningIsRejectedBeforeAnyWork(@TempDir dir: Path) {
    val appIn = jar(dir.resolve("app-in.jar"), mapOf("app/Holder.class" to holderBytes()))
    val failure = assertThrows(IllegalArgumentException::class.java) {
      AssemblySession(
        modules = listOf(AssemblyModule("app", appIn, dir.resolve("app-out.jar"), ObfuscationConfig(
          applicationPackages = listOf("app"), seed = 1))),
        renameConfig = ObfuscationConfig(renameClasses = true, flattenPackages = true, seed = 7),
      ).run()
    }
    assertTrue(failure.message!!.contains("flattenPackages requires a valid targetPackage")) { failure.message!! }
    assertFalse(Files.exists(dir.resolve("app-out.jar")))
  }

  @Test fun invalidSignaturesAreReportedPerArtifact(@TempDir dir: Path) {
    val appIn = jar(dir.resolve("app-in.jar"), mapOf(
      "app/Holder.class" to holderBytes(), "META-INF/APP.SF" to "Signature-Version: 1.0\n".toByteArray()))
    val result = AssemblySession(
      modules = listOf(AssemblyModule("app", appIn, dir.resolve("app-out.jar"), ObfuscationConfig(
        applicationPackages = listOf("app"), seed = 1))),
      renameConfig = ObfuscationConfig(renameClasses = true, seed = 7),
    ).run()
    assertTrue(result.warnings.getValue("app").any { it.contains("Removed invalid JAR signatures: META-INF/APP.SF") }) {
      result.warnings.toString()
    }
  }
  private fun virtualizingSession(dir: Path, mode: VirtualizationSelectionMode) = AssemblySession(
    modules = listOf(AssemblyModule("app", jar(dir.resolve("app-in.jar"), mapOf("app/Holder.class" to holderBytes())),
      dir.resolve("app-out.jar"), ObfuscationConfig(applicationPackages = listOf("app"),
        virtualizeMethods = listOf("app/Holder\\.<init>.*"), virtualizationSelectionMode = mode, seed = 1))),
    renameConfig = ObfuscationConfig(renameClasses = true, seed = 7),
  )

  @Test fun ineligibleSelectedMethodIsReportedAsAWarningInEligibleMode(@TempDir dir: Path) {
    val result = virtualizingSession(dir, VirtualizationSelectionMode.ELIGIBLE).run()
    assertTrue(result.warnings.getValue("app").any { it.startsWith("Skipped: Cannot virtualize app/Holder.<init>") }) {
      result.warnings.toString()
    }
  }

  @Test fun ineligibleSelectedMethodAbortsInStrictModeNamingTheArtifact(@TempDir dir: Path) {
    val failure = assertThrows(IllegalArgumentException::class.java) {
      virtualizingSession(dir, VirtualizationSelectionMode.STRICT).run()
    }
    assertTrue(failure.message!!.startsWith("Artifact 'app': Cannot virtualize app/Holder.<init>")) { failure.message!! }
  }
}
