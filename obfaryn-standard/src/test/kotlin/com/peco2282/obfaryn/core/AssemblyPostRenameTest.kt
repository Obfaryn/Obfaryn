package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.assembly.TransformationPackage
import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.protection.TransformationBudget
import com.peco2282.obfaryn.api.transformer.MemberKey
import com.peco2282.obfaryn.api.transformer.PipelineConfigurer
import com.peco2282.obfaryn.api.transformer.RenamingTransformer
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.standard.AssemblyModule
import com.peco2282.obfaryn.standard.AssemblySession
import com.peco2282.obfaryn.standard.RecordingPackageState
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * Work that a single-artifact run performs after renaming -- call indirection, integrity sealing and
 * any pass or output processor that relies on final names -- must behave the same in a cross-artifact
 * [AssemblySession], where renaming is one whole-program step. Every case runs the output JARs
 * together, without the originals on the class path.
 */
class AssemblyPostRenameTest {
  private val sources = mapOf(
    "api/Shape" to """package api; public abstract class Shape {
      public abstract int area();
      protected int scale(int x) { return x * 2; }
      public static int twice(int v) { return v + v; } }""",
    "api/Square" to """package api; public class Square extends Shape {
      private final int s; public Square(int s) { this.s = s; }
      public int area() { return Shape.twice(s) + square(); }
      public int square() { return s * s; } }""",
    "api/Rect" to """package api; public class Rect extends Shape {
      private final int w, h; public Rect(int w, int h) { this.w = w; this.h = h; }
      public int area() { return w * h; } }""",
    "app/Tri" to """package app; public class Tri extends api.Shape {
      public int area() { return scale(3); } }""",
    "app/Main" to """package app; import api.*; public class Main {
      public static String run(int n) {
        Shape s;
        if (n > 3) s = new Square(n); else s = new Rect(n, 2);
        int total = s.area() + Shape.twice(n) + new Tri().area();
        for (int i = 0; i < 3; i++) if ((total & 1) == 0) total += i; else total -= n;
        return "total=" + total; }
      public static int calc(int n) { return Shape.twice(n) * 3 + 1; }
      public static int boxed(Square s) { return s.square() + 1; }
      public static String label() { return "alpha".concat("beta").concat("gamma"); }
      public static int viaVm(int n) { return boxed(new Square(n)); } }""",
  )

  private class Program(val api: Path, val app: Path)

  /** Compiles [sources] together and packages each top-level package as its own artifact. */
  private fun compile(dir: Path): Program {
    val files = sources.map { (name, text) ->
      dir.resolve("src/$name.java").also { Files.createDirectories(it.parent); Files.write(it, text.toByteArray()) }
    }
    val classes = dir.resolve("classes").also(Files::createDirectories)
    val errors = ByteArrayOutputStream()
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, ByteArrayOutputStream(), errors,
      "--release", "8", "-Xlint:-options", "-d", classes.toString(), *files.map(Path::toString).toTypedArray())) { errors.toString() }
    fun pack(root: String): Path = dir.resolve("$root-in.jar").also { out ->
      JarOutputStream(Files.newOutputStream(out)).use { jar ->
        for (file in classes.resolve(root).toFile().listFiles()!!.sorted()) {
          jar.putNextEntry(JarEntry("$root/${file.name}")); jar.write(file.readBytes()); jar.closeEntry()
        }
      }
    }
    return Program(pack("api"), pack("app"))
  }

  private fun config(root: String, seed: Long) = ObfuscationConfig(applicationPackages = listOf(root), platform = "generic",
    stringEncryption = false, numberObfuscation = false, verifyOutput = true, seed = seed)

  private val rename = ObfuscationConfig(seed = 7)

  private class Output(val mapping: String, val api: Path, val app: Path)

  private fun assemble(dir: Path, api: ObfuscationConfig, app: ObfuscationConfig,
    rename: ObfuscationConfig = this.rename): Output {
    val program = compile(dir)
    val apiOut = dir.resolve("api-out.jar"); val appOut = dir.resolve("app-out.jar")
    val result = AssemblySession(listOf(AssemblyModule("api", program.api, apiOut, api),
      AssemblyModule("app", program.app, appOut, app)), rename).run()
    return Output(result.mapping, apiOut, appOut)
  }

  private fun newClass(mapping: String, original: String) =
    mapping.lineSequence().first { it.startsWith("$original -> ") }.substringAfter("-> ").trim()

  private fun newMethod(mapping: String, prefix: String) =
    mapping.lineSequence().first { it.trim().startsWith(prefix) }.substringAfterLast("-> ").trim()

  private fun nodes(jar: Path): List<ClassNode> = JarFile(jar.toFile()).use { file ->
    file.entries().asSequence().filter { it.name.endsWith(".class") }.map { entry ->
      ClassNode().also { node -> file.getInputStream(entry).use { ClassReader(it).accept(node, 0) } }
    }.toList()
  }

  private fun expected(n: Int): String {
    var total = (if (n > 3) n + n + n * n else n * 2) + n + n + 6
    for (i in 0 until 3) if (total and 1 == 0) total += i else total -= n
    return "total=$total"
  }

  private fun assertRuns(output: Output) {
    URLClassLoader(arrayOf(output.api.toUri().toURL(), output.app.toUri().toURL()), null).use { loader ->
      val main = loader.loadClass(newClass(output.mapping, "app/Main").replace('/', '.'))
      val run = main.getMethod(newMethod(output.mapping, "app/Main.run("), Int::class.java)
      val calc = main.getMethod(newMethod(output.mapping, "app/Main.calc("), Int::class.java)
      val viaVm = main.getMethod(newMethod(output.mapping, "app/Main.viaVm("), Int::class.java)
      assertEquals("alphabetagamma", main.getMethod(newMethod(output.mapping, "app/Main.label(")).invoke(null))
      for (n in listOf(0, 1, 3, 4, 9)) {
        assertEquals(expected(n), run.invoke(null, n))
        assertEquals(n * 6 + 1, calc.invoke(null, n))
        assertEquals(n * n + 1, viaVm.invoke(null, n))
      }
    }
  }

  @Test fun recomputedFramesResolveTypesOfSiblingArtifacts(@TempDir dir: Path) {
    assertRuns(assemble(dir, config("api", 1), config("app", 2).copy(controlFlowMode = ControlFlowMode.LIGHT)))
  }

  @Test fun virtualizedMethodMayCallASiblingArtifact(@TempDir dir: Path) {
    assertRuns(assemble(dir, config("api", 1), config("app", 2).copy(virtualizeMethods = listOf("app/Main\\.(calc|boxed).*"))))
  }

  @Test fun artifactsMayShareABodySeed(@TempDir dir: Path) {
    fun virtualized(root: String, method: String) = config(root, 5).copy(virtualizeMethods = listOf(method))
    assertRuns(assemble(dir, virtualized("api", "api/Shape\\.twice.*"), virtualized("app", "app/Main\\.calc.*")))
  }

  @Test fun callIndirectionUsesFinalNamesAcrossArtifacts(@TempDir dir: Path) {
    val output = assemble(dir, config("api", 5).copy(callIndirection = true), config("app", 5).copy(callIndirection = true))
    assertRuns(output)
    val shape = newClass(output.mapping, "api/Shape")
    val main = nodes(output.app).single { it.name == newClass(output.mapping, "app/Main") }
    val code = main.methods.filter { !it.name.startsWith("<") }.flatMap { it.instructions.toList() }
    assertTrue(code.none { it is MethodInsnNode && it.owner == shape }) { "calls into the sibling must be indirected" }
    assertTrue(code.any { it is InvokeDynamicInsnNode && it.bsm.owner.startsWith("obf/") })
    val helpers = { jar: Path -> nodes(jar).map { it.name }.filter { it.startsWith("obf/") }.toSet() }
    assertTrue(helpers(output.api).isNotEmpty() && helpers(output.app).isNotEmpty())
    assertTrue((helpers(output.api) intersect helpers(output.app)).isEmpty()) { "a shared seed must not reuse helper names" }
  }

  @Test fun prelinkedCallsRunInAnAssembly(@TempDir dir: Path) {
    val output = assemble(dir, config("api", 1), config("app", 2).copy(callIndirection = true, prelinkCalls = true))
    assertRuns(output)
    assertTrue(nodes(output.app).any { it.name == "com/peco2282/obfaryn/runtime/ProtectionRuntime" })
    assertTrue(nodes(output.app).single { it.name == newClass(output.mapping, "app/Main") }
      .methods.any { it.name == "\$obfaryn\$prelink" })
  }

  @Test fun passesAndOutputProcessorsAfterTheRenameSeeFinalNames(@TempDir dir: Path) {
    RecordingPackageState.reset()
    RecordingPackageState.registerPostRenamePass = true
    try {
      val program = compile(dir)
      val out = dir.resolve("app-out.jar")
      val result = AssemblySession(listOf(
        AssemblyModule("api", program.api, dir.resolve("api-out.jar"), config("api", 1)),
        AssemblyModule("app", program.app, out, config("app", 2), packageIds = listOf("test-recorder"))), rename).run()
      val final = setOf(newClass(result.mapping, "app/Main"), newClass(result.mapping, "app/Tri"))
      assertEquals(final, RecordingPackageState.seenClasses["pass"])
      assertEquals(final, RecordingPackageState.seenClasses["beforeWrite"])
      assertTrue(result.reports.getValue("app").any { it.id == "test-after-rename" })
    } finally { RecordingPackageState.reset() }
  }

  @Test fun growthBudgetAccumulatesAcrossTheRename(@TempDir dir: Path) {
    // Each pass adds 3 instructions, one before the rename and one after it. Either fits a limit of 5
    // alone; together they do not, so the second must be measured against the original body and undone.
    fun outcomes(limit: Int): Map<String, Set<String>> {
      RecordingPackageState.reset()
      RecordingPackageState.growBy = 3
      try {
        val at = Files.createDirectory(dir.resolve("limit-$limit"))
        val program = compile(at)
        val result = AssemblySession(listOf(
          AssemblyModule("api", program.api, at.resolve("api-out.jar"), config("api", 1)),
          AssemblyModule("app", program.app, at.resolve("app-out.jar"),
            config("app", 2).copy(transformationBudget = TransformationBudget(maxAddedInstructions = limit)),
            packageIds = listOf("test-recorder"), noDefaultPackage = true)), rename).run()
        return result.reports.getValue("app").associate { report ->
          report.id to report.methods.filter { it.method.startsWith("app/Main.run") }.map { it.status }.toSet()
        }
      } finally { RecordingPackageState.reset() }
    }
    assertEquals(mapOf("test-grow-before" to setOf("applied"), "test-grow-after" to setOf("rejected")), outcomes(5))
    assertEquals(mapOf("test-grow-before" to setOf("applied"), "test-grow-after" to setOf("applied")), outcomes(6))
  }

  private fun keys(dir: Path): Pair<Path, Path> {
    val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    return Files.write(dir.resolve("private.der"), pair.private.encoded) to Files.write(dir.resolve("public.der"), pair.public.encoded)
  }

  private fun tamper(jar: Path) {
    val entries = JarFile(jar.toFile()).use { file ->
      file.entries().toList().filterNot { it.isDirectory }.map { it.name to file.getInputStream(it).readBytes() }
    }
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      for ((name, data) in entries + ("extra.txt" to byteArrayOf(1))) {
        out.putNextEntry(JarEntry(name)); out.write(data); out.closeEntry()
      }
    }
  }

  private fun assertTamperedFails(output: Output) {
    val failure = assertThrows(Throwable::class.java) { assertRuns(output) }
    val causes = generateSequence(failure) { (it as? InvocationTargetException)?.targetException ?: it.cause }.toList()
    assertTrue(causes.any { it is SecurityException }) { causes.toString() }
  }

  @Test fun everyArtifactIsSealedAndVerifiesItself(@TempDir dir: Path) {
    val (private, public) = keys(dir)
    fun sealed(root: String) = config(root, 5).copy(integrityPrivateKey = private, integrityPublicKey = public)
    val output = assemble(dir, sealed("api"), sealed("app"))
    assertRuns(output)
    tamper(output.api) // the untouched consumer must not vouch for its sibling
    assertTamperedFails(output)
  }

  @Test fun integrityMayBeEnabledForOneArtifactOnly(@TempDir dir: Path) {
    val (private, public) = keys(dir)
    val output = assemble(dir, config("api", 1).copy(callIndirection = true),
      config("app", 2).copy(integrityPrivateKey = private, integrityPublicKey = public, callIndirection = true))
    assertRuns(output)
    tamper(output.app)
    assertTamperedFails(output)
  }

  @Test fun integrityKeyBindingDerivesStringKeysPerArtifact(@TempDir dir: Path) {
    val (private, public) = keys(dir)
    fun bound(root: String) = config(root, 5).copy(stringEncryption = true, integrityPrivateKey = private,
      integrityPublicKey = public, integrityKeyBinding = IntegrityKeyBinding.KEY)
    val output = assemble(dir, bound("api"), bound("app"))
    assertTrue(nodes(output.app).any { node -> node.methods.any { it.name == "keySeed" && it.desc == "()I" } })
    assertRuns(output)
  }

  @Test fun integrityKeyBindingSurvivesRenamedCarriers(@TempDir dir: Path) {
    // Stripping metadata lets the whole-program rename reach generated classes outside the roots.
    val (private, public) = keys(dir)
    fun bound(root: String) = config(root, 5).copy(stringEncryption = true, integrityPrivateKey = private,
      integrityPublicKey = public, integrityKeyBinding = IntegrityKeyBinding.KEY)
    val output = assemble(dir, bound("api"), bound("app"), rename.copy(stripKotlinMetadata = true))
    assertRuns(output)
    val carrier = nodes(output.app).single { node -> node.methods.any { method ->
      method.instructions.any { it is MethodInsnNode && it.name == "keySeed" && it.desc == "()I" } } }.name
    assertTrue(output.mapping.lineSequence().any { it.startsWith("obf/S") && it.trim().endsWith(" -> $carrier") }) { output.mapping }
  }

  @Test fun aFailingSealRestoresPreviousOutputs(@TempDir dir: Path) {
    val (private, _) = keys(dir)
    val (_, otherPublic) = keys(Files.createDirectory(dir.resolve("other")))
    val previous = Files.write(dir.resolve("api-out.jar"), byteArrayOf(1, 2, 3))
    assertThrows(IllegalArgumentException::class.java) {
      assemble(dir, config("api", 1), config("app", 2).copy(integrityPrivateKey = private, integrityPublicKey = otherPublic))
    }
    assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(previous))
  }

  // --- options a single-artifact run honors that the assembly used to drop without a word ---

  @Test fun chainedKeysAreHonored(@TempDir dir: Path) {
    fun chained(root: String, mode: ChainedKeys) = config(root, 5).copy(stringEncryption = true, chainedKeys = mode)
    val plain = assemble(Files.createDirectory(dir.resolve("off")), config("api", 5), chained("app", ChainedKeys.OFF))
    val linear = assemble(Files.createDirectory(dir.resolve("on")), config("api", 5), chained("app", ChainedKeys.LINEAR))
    assertRuns(plain); assertRuns(linear)
    assertFalse(Files.readAllBytes(plain.app).contentEquals(Files.readAllBytes(linear.app)))
    assertThrows(IllegalStateException::class.java) {
      assemble(Files.createDirectory(dir.resolve("bad")), config("api", 5), chained("app", ChainedKeys.DOMINATOR))
    }
  }

  @Test fun dryRunIsRejectedInsteadOfWriting(@TempDir dir: Path) {
    val failure = assertThrows(IllegalArgumentException::class.java) {
      assemble(dir, config("api", 1), config("app", 2).copy(dryRun = true))
    }
    assertTrue("'app'" in failure.message!! && "dryRun" in failure.message!!, failure.message)
    assertFalse(Files.exists(dir.resolve("app-out.jar")))
  }

  @Test fun aSelectorThatMatchesNothingIsReported(@TempDir dir: Path) {
    val program = compile(dir)
    val result = AssemblySession(listOf(AssemblyModule("api", program.api, dir.resolve("api-out.jar"),
      config("api", 1).copy(virtualizeMethods = listOf("api/Nothing.*")))), rename).run()
    assertTrue(result.warnings.getValue("api").any { "No methods virtualized" in it }) { result.warnings.toString() }
  }

  @Test fun customPackagesAndPipelineConfigurersApplyToTheirArtifact(@TempDir dir: Path) {
    val program = compile(dir)
    val seen = mutableListOf<String>()
    val custom = TransformationPackage { _, registry -> registry.add(object : Transformer {
      override val id = "custom"
      override val order = 1
      override fun transform(context: ObfuscationContext) { seen += "custom:" + context.classes.keys.sorted() }
    }) }
    val otherRenamer = object : RenamingTransformer {
      override val id = StandardPassIds.RENAME
      override val order = 40
      override val classMapping = emptyMap<String, String>()
      override val methodMapping = emptyMap<MemberKey, String>()
      override val fieldMapping = emptyMap<MemberKey, String>()
      override fun mappingText() = ""
      override fun transform(context: ObfuscationContext) { seen += "renamer" }
    }
    val encrypting = config("app", 2).copy(stringEncryption = true)
    val result = AssemblySession(listOf(
      AssemblyModule("api", program.api, dir.resolve("api-out.jar"), config("api", 1)),
      AssemblyModule("app", program.app, dir.resolve("app-out.jar"), encrypting, customPackages = listOf(custom),
        pipelineConfigurers = listOf(PipelineConfigurer {
          disable(StandardPassIds.STRING_ENCRYPTION)
          replace(StandardPassIds.RENAME, otherRenamer)
        }))), rename).run()
    assertEquals(listOf("custom:[app/Main, app/Tri]"), seen)
    assertTrue(result.reports.getValue("app").none { it.id == StandardPassIds.STRING_ENCRYPTION })
    assertTrue(result.warnings.getValue("app").any { "Renaming pass 'rename' was not run" in it })
    assertTrue(result.warnings.getValue("api").none { "Renaming pass" in it })
    assertRuns(Output(result.mapping, dir.resolve("api-out.jar"), dir.resolve("app-out.jar")))
  }

  @Test fun aDependencyListedOnlyForOneArtifactIsResolved(@TempDir dir: Path) {
    // The lib types are external and named only by app's own configuration, not by the session. The
    // rename must still know which methods they pin, and frame recomputation how they relate.
    val classes = Files.createDirectories(dir.resolve("ext"))
    val files = mapOf(
      "lib/Task" to "package lib; public abstract class Task { public abstract int perform(); }",
      "lib/One" to "package lib; public class One extends Task { public int perform() { return 1; } }",
      "lib/Two" to "package lib; public class Two extends Task { public int perform() { return 2; } }",
      "app/Impl" to """package app; public class Impl extends lib.Task {
        public int perform() { return pick(3); }
        public int pick(int n) { lib.Task t; if (n > 2) t = new lib.One(); else t = new lib.Two(); return t.perform(); } }""")
      .map { (name, text) -> classes.resolve("$name.java").also { Files.createDirectories(it.parent); Files.write(it, text.toByteArray()) } }
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, ByteArrayOutputStream(),
      "--release", "8", "-Xlint:-options", *files.map(Path::toString).toTypedArray()))
    fun pack(jar: String, vararg names: String) = dir.resolve(jar).also { out ->
      JarOutputStream(Files.newOutputStream(out)).use { for (name in names) {
        it.putNextEntry(JarEntry("$name.class")); it.write(Files.readAllBytes(classes.resolve("$name.class"))); it.closeEntry()
      } }
    }
    val lib = pack("lib.jar", "lib/Task", "lib/One", "lib/Two")
    val out = dir.resolve("app-out.jar")
    val result = AssemblySession(listOf(AssemblyModule("app", pack("app.jar", "app/Impl"), out,
      config("app", 1).copy(classpath = listOf(lib), controlFlowMode = ControlFlowMode.LIGHT))), rename).run()
    URLClassLoader(arrayOf(out.toUri().toURL(), lib.toUri().toURL()), null).use { loader ->
      val impl = loader.loadClass(newClass(result.mapping, "app/Impl").replace('/', '.'))
      assertEquals(1, loader.loadClass("lib.Task").getMethod("perform").invoke(impl.getConstructor().newInstance()))
      assertFalse(impl.declaredMethods.any { it.name == "pick" }) { "methods the dependency does not pin are renamed" }
    }
  }

  @Test fun aPassMayRequireTheRenameEvenWithoutTheStandardRecipe(@TempDir dir: Path) {
    val seen = mutableListOf<String>()
    val custom = TransformationPackage { _, registry -> registry.add(object : Transformer {
      override val id = "needs-rename"
      override val order = 0
      override val requires = setOf(StandardPassIds.RENAME)
      override fun transform(context: ObfuscationContext) { seen += context.classes.keys }
    }) }
    val result = AssemblySession(listOf(AssemblyModule("api", compile(dir).api, dir.resolve("api-out.jar"),
      config("api", 1), noDefaultPackage = true, customPackages = listOf(custom))), rename).run()
    assertEquals(setOf("api/Shape", "api/Square", "api/Rect").map { newClass(result.mapping, it) }.toSet(), seen.toSet())
  }
}
