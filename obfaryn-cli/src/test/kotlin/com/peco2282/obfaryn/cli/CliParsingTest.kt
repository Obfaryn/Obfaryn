package com.peco2282.obfaryn.cli

import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.core.KotlinMetadataMode
import com.peco2282.obfaryn.core.transformer.VirtualizationSelectionMode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText

class CliParsingTest {
  @TempDir lateinit var dir: Path

  private data class Result(val status: Int, val out: String, val err: String)

  private fun run(vararg args: String): Result {
    val out = StringWriter()
    val err = StringWriter()
    val status = runCli(arrayOf(*args), PrintWriter(out, true), PrintWriter(err, true))
    return Result(status, out.toString(), err.toString())
  }

  private fun input(name: String = "input.jar"): Path = dir.resolve(name).also { path ->
    JarOutputStream(Files.newOutputStream(path)).use { jar ->
      jar.putNextEntry(JarEntry("resource.txt"))
      jar.write("unchanged resource".toByteArray())
      jar.closeEntry()
    }
  }

  @Test fun listExtensionsReportsProvidersVisibleOnTheClasspathWithoutTransforming() {
    val result = run("list-extensions")
    assertEquals(0, result.status, result.err)
    assertTrue(result.out.contains("Platforms"))
    assertTrue(result.out.contains("generic"))
    assertTrue(result.out.contains("example - Example framework"))
    assertTrue(result.out.contains("Transformation packages"))
    assertTrue(result.out.contains("example-padding"))
  }

  @Test fun listExtensionsRejectsAMissingExtensionJar() {
    val result = run("list-extensions", "--extension", dir.resolve("missing.jar").toString())
    assertNotEquals(0, result.status)
    assertTrue(result.err.contains("Extension JAR does not exist"), result.err)
  }

  private fun preset(name: String, vararg lines: String): Path {
    val presets = dir.resolve("presets")
    Files.createDirectories(presets)
    val file = presets.resolve("$name.args")
    file.writeText(lines.joinToString("\n"))
    return presets
  }

  @Test fun presetExpandsIntoTheSameArgumentsAsAnArgsFile() {
    val presets = preset("dry", "--dry-run")
    val input = input()
    val output = dir.resolve("out.jar")
    val report = dir.resolve("report.json")
    val result = run(input.toString(), "--preset-dir", presets.toString(), "--preset", "dry",
      "-o", output.toString(), "--report", report.toString())
    assertEquals(0, result.status, result.err)
    assertFalse(Files.exists(output))
    assertTrue(report.readText().contains("\"dryRun\": true"), report.readText())
  }

  @Test fun presetComposesWithOrdinaryFlagsAndSubcommand() {
    val presets = preset("no-rename", "--no-rename")
    val input = input()
    val output = dir.resolve("out.jar")
    val result = run("obfuscate", input.toString(), "--preset-dir", presets.toString(),
      "--preset", "no-rename", "--seed=7", "-o", output.toString())
    assertEquals(0, result.status, result.err)
    assertTrue(Files.exists(output))
  }

  @Test fun presetRejectsAnUnknownName() {
    val result = run(input().toString(), "--preset-dir", dir.toString(), "--preset", "missing-preset")
    assertEquals(2, result.status)
    assertTrue(result.err.contains("Unknown preset: missing-preset"), result.err)
  }

  @Test fun presetRejectsAnUnsafeName() {
    val result = run(input().toString(), "--preset", "../escape")
    assertEquals(2, result.status)
    assertTrue(result.err.contains("Invalid preset name"), result.err)
  }

  @Test fun stacktraceIsOmittedByDefaultAndPrintedWhenRequested() {
    val missing = dir.resolve("missing.jar").toString()
    val quiet = run(missing)
    assertEquals(2, quiet.status)
    assertTrue(quiet.err.contains("Error: Input JAR does not exist"), quiet.err)
    assertFalse(quiet.err.contains("\tat "), quiet.err)

    val verbose = run(missing, "--stacktrace")
    assertEquals(2, verbose.status)
    assertTrue(verbose.err.contains("Error: Input JAR does not exist"), verbose.err)
    assertTrue(verbose.err.contains("IllegalArgumentException"), verbose.err)
    assertTrue(verbose.err.contains("\tat "), verbose.err)
  }

  @Test fun stacktraceAlsoAppliesToPresetExpansionFailures() {
    val result = run(input().toString(), "--preset", "missing-preset", "--stacktrace")
    assertEquals(2, result.status)
    assertTrue(result.err.contains("Error: Unknown preset: missing-preset"), result.err)
    assertTrue(result.err.contains("\tat "), result.err)
  }

  @Test fun listPresetsReportsPresetsVisibleInTheGivenDirectory() {
    val presets = preset("mypreset", "--no-rename")
    val result = run("list-presets", "--preset-dir", presets.toString())
    assertEquals(0, result.status, result.err)
    assertTrue(result.out.contains("mypreset"), result.out)
  }

  @Test fun listPresetsReportsNoneFoundWhenEmpty() {
    val result = run("list-presets", "--preset-dir", dir.resolve("empty").toString())
    assertEquals(0, result.status, result.err)
    assertTrue(result.out.contains("none found"), result.out)
  }

  @Test fun helpSucceedsWithoutRequiredInputs() {
    for (args in listOf(arrayOf("--help"), arrayOf("-h"), arrayOf("obfuscate", "--help"),
      arrayOf("deobfuscate-stacktrace", "--help"), arrayOf("completion", "--help"))) {
      val result = run(*args)
      assertEquals(0, result.status, result.err)
      assertTrue(result.out.contains("Usage: obfaryn"), result.out)
      assertEquals("", result.err)
    }
    val help = run("--help").out
    assertTrue(help.contains("--keep-debug-info"))
    assertTrue(help.contains("--no-string-constant-fields"))
    assertTrue(help.contains("--no-number-constant-fields"))
  }

  @Test fun externalizeFlagsReachConfigurationAndDefaultOff() {
    cliCommandLine().run {
      parseArgs("input.jar")
      val config = getCommand<RootCommand>().obfuscation.configuration()
      assertFalse(config.externalizeStrings); assertFalse(config.externalizeNumbers)
    }
    cliCommandLine().run {
      parseArgs("input.jar", "--externalize-strings", "--externalize-numbers")
      val config = getCommand<RootCommand>().obfuscation.configuration()
      assertTrue(config.externalizeStrings); assertTrue(config.externalizeNumbers)
    }
  }

  @Test fun explicitModesAndFeatureExclusionsReachConfigurationInBothInvocations() {
    for (prefix in listOf(emptyList(), listOf("obfuscate"))) {
      val cli = cliCommandLine()
      val parsed = cli.parseArgs(*(prefix + listOf("input.jar", "--protection", "strong",
        "--lightweight-control-flow", "--control-flow-mode", "none",
        "--disable-feature", "calls=example/Physics\\.step\\(I\\)I",
        "--disable-feature", "integer-arithmetic=example/.*", "--no-rename-methods")).toTypedArray())
      val command = if (prefix.isEmpty()) cli.getCommand<RootCommand>().obfuscation
        else parsed.subcommand().commandSpec().userObject() as ObfuscateCommand
      val config = command.configuration()
      assertEquals(ControlFlowMode.NONE, config.effectiveControlFlowMode)
      assertEquals(2, config.protectionRules.size)
      assertEquals(mapOf(BodyFeature.CALLS to false), config.protectionRules[0].features)
      assertTrue(Regex(config.protectionRules[0].methodPattern).matches("example/Physics.step(I)I"))
      assertTrue(config.renameClasses)
      assertFalse(config.renameMethods)
      assertTrue(config.renameFields)
    }
  }

  @Test fun invalidFeatureRulesFailBeforeWritingArtifacts() {
    val input = input()
    for (value in listOf("calls", "calls=", "unknown=.*", "strings=[")) {
      assertEquals(2, run(input.toString(), "--disable-feature", value).status, value)
      assertFalse(Files.exists(dir.resolve("input-obfuscated.jar")))
    }
    assertEquals(2, run(input.toString(), "--control-flow-mode", "invalid").status)
  }

  @Test fun explicitNoneOverridesStrongAndFeatureRulesAffectTheEmittedJar() {
    val source = dir.resolve("App.java")
    source.writeText("""
      package example;
      public class App {
        public static String first() { return "first secret"; }
        public static String second() { return "second secret"; }
      }
    """.trimIndent())
    val classes = dir.resolve("classes")
    Files.createDirectories(classes)
    assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "--release", "8", "-d", classes.toString(), source.toString()))
    val input = dir.resolve("application.jar")
    JarOutputStream(Files.newOutputStream(input)).use { jar ->
      jar.putNextEntry(JarEntry("example/App.class"))
      jar.write(Files.readAllBytes(classes.resolve("example/App.class")))
      jar.closeEntry()
    }
    val result = run(input.toString(), "--platform", "generic", "--application-package", "example",
      "--protection", "strong", "--control-flow-mode", "none", "--no-rename",
      "--disable-feature", "strings=example/App\\.first\\(\\)Ljava/lang/String;")
    assertEquals(0, result.status, result.err)
    assertFalse(result.out.contains("Transformer control-flow:"), result.out)
    val output = dir.resolve("application-obfuscated.jar")
    java.util.jar.JarFile(output.toFile()).use { jar ->
      val bytes = jar.getInputStream(jar.getJarEntry("example/App.class")).readBytes()
      val text = String(bytes, Charsets.ISO_8859_1)
      assertTrue(text.contains("first secret"))
      assertFalse(text.contains("second secret"))
    }
    java.net.URLClassLoader(arrayOf(output.toUri().toURL()), ClassLoader.getSystemClassLoader().parent).use { loader ->
      val type = loader.loadClass("example.App")
      assertEquals("first secret", type.getMethod("first").invoke(null))
      assertEquals("second secret", type.getMethod("second").invoke(null))
    }
  }

  @Test fun validationErrorsReturnWithoutExitingJvm() {
    for (args in listOf(emptyArray(), arrayOf("obfuscate"), arrayOf("input.jar", "--unknown"), arrayOf("input.jar", "--output"),
      arrayOf("--seed=not-a-number", "input.jar"), arrayOf("--virtualization-mode=other", "input.jar"),
      arrayOf("--platform-option=broken", "input.jar"), arrayOf("--platform-option==empty-key", "input.jar"),
      arrayOf("deobfuscate-stacktrace", "trace.txt"), arrayOf("completion", "fish"))) {
      val result = run(*args)
      assertEquals(2, result.status, args.joinToString(" "))
      assertTrue(result.err.isNotBlank(), args.joinToString(" "))
      assertEquals("", result.out)
    }
    val result = run("--virtualization-runtime-group-size=0", input().toString())
    assertEquals(2, result.status)
    assertTrue(result.err.contains("--virtualization-runtime-group-size must be positive"), result.err)
    assertFalse(Files.exists(dir.resolve("input-obfuscated.jar")))
    assertTrue(run(dir.resolve("missing.jar").toString()).err.contains("Input JAR does not exist"))
  }

  @Test fun legacyInvocationUsesSiblingDefaultOutputAndAllowsOptionsFirst() {
    val input = input("a file.jar")
    val result = run("--seed=42", "--no-rename", input.toString(), "--verify-output")
    assertEquals(0, result.status, result.err)
    val output = dir.resolve("a file-obfuscated.jar")
    assertTrue(Files.isRegularFile(output))
    assertTrue(result.out.contains("Output: $output"), result.out)
    assertTrue(Files.isRegularFile(input))
  }

  @Test fun explicitObfuscateSupportsEqualsAndDefaultOutput() {
    val input = input()
    val result = run("obfuscate", "--no-rename", input.toString(), "--seed=5")
    assertEquals(0, result.status, result.err)
    assertTrue(Files.isRegularFile(dir.resolve("input-obfuscated.jar")))
    val explicit = dir.resolve("explicit.jar")
    assertEquals(0, run("obfuscate", "--output=$explicit", input.toString()).status)
    assertTrue(Files.isRegularFile(explicit))
  }

  @Test fun argumentFilesSupportQuotedPathsCommentsAndRepeatableOptions() {
    val input = input("file with spaces.jar")
    val report = dir.resolve("report with spaces.json")
    val args = dir.resolve("arguments.txt")
    args.writeText("""
      # A comment, not an argument
      obfuscate
      --dry-run
      --seed=42
      --application-package example.first
      --application-package example.second
      --report "$report"
      "$input"
    """.trimIndent())
    val result = run("@$args")
    assertEquals(0, result.status, result.err)
    assertTrue(report.readText().contains("\"dryRun\": true"))
    assertFalse(Files.exists(dir.resolve("file with spaces-obfuscated.jar")))
  }

  @Test fun summaryAndDetailedReportCannotOverwriteOneAnotherOrTheInput() {
    val input = input()
    val shared = dir.resolve("shared.json")
    val before = Files.readAllBytes(input)
    val collision = run(input.toString(), "--report", shared.toString(), "--transformation-report", shared.toString())
    assertEquals(2, collision.status)
    assertTrue(collision.err.contains("--report must use a different file"))
    assertFalse(Files.exists(shared))
    assertEquals(2, run(input.toString(), "--report", input.toString()).status)
    assertArrayEquals(before, Files.readAllBytes(input))
  }

  @Test fun summaryCannotAliasAFutureOutputThroughSymbolicLinks() {
    val input = input()
    val before = Files.readAllBytes(input)
    val real = Files.createDirectory(dir.resolve("real"))
    val alias = Files.createSymbolicLink(dir.resolve("alias"), real)
    val output = real.resolve("result.jar")
    val summary = alias.resolve("result.jar")
    val result = run(input.toString(), "--output", output.toString(), "--report", summary.toString())
    assertEquals(2, result.status)
    assertTrue(result.err.contains("--report must use a different file"), result.err)
    assertFalse(Files.exists(output))
    assertArrayEquals(before, Files.readAllBytes(input))

    val dangling = Files.createSymbolicLink(dir.resolve("future.jar"), output)
    assertEquals(2, run(input.toString(), "--output", output.toString(), "--report", dangling.toString()).status)
    assertFalse(Files.exists(output))
    assertArrayEquals(before, Files.readAllBytes(input))
  }

  @Test fun growthAllowanceWorksForDefaultAndExplicitCommands() {
    for (prefix in listOf(emptyArray<String>(), arrayOf("obfuscate"))) {
      for (allowance in listOf(0, 48)) {
        val cli = cliCommandLine()
        cli.parseArgs(*prefix, "input.jar", "--growth-allowance-instructions", allowance.toString())
        val command = if (prefix.isEmpty()) cli.getCommand<RootCommand>().obfuscation
          else cli.subcommands.getValue("obfuscate").getCommand<ObfuscateCommand>()
        assertEquals(allowance, command.configuration().transformationBudget.growthAllowanceInstructions)
      }
      val result = run(*prefix, input().toString(), "--growth-allowance-instructions", "-1")
      assertNotEquals(0, result.status)
      assertTrue(result.err.contains("Growth allowance must be non-negative"), result.err)
    }
  }

  @Test fun everyExistingOptionAndNewSwitchesReachConfiguration() {
    val cli = cliCommandLine()
    cli.parseArgs("input.jar", "-o", "out.jar", "--mapping", "mapping.txt", "--report", "report.json",
      "--platform", "generic", "--platform-option", "mode=first", "--platform-option=mode=second=value", "--platform-option", "empty=",
      "--seed", "-10", "--keep", "example.Keep", "--keep", "example.Keep#method()V",
      "--exclude-class", "excluded/.*", "--exclude-resource", "private/.*", "--exclude-renaming", "stable/.*",
      "--target-package", "hidden", "--flatten-packages", "--control-flow", "--call-indirection", "--prelink-calls", "--integer-arithmetic", "--arithmetic-operations", "4",
      "--max-input-instructions", "1000", "--max-input-branches", "64", "--max-added-instructions", "128",
      "--max-growth-percent", "200", "--growth-allowance-instructions", "48", "--max-output-code-bytes", "60000", "--transformation-report", "methods.json",
      "--integrity-private-key", "private.der", "--integrity-public-key", "public.der", "--integrity-key-binding", "key", "--chained-keys", "linear", "--split-key-material",
      "--virtualize-method", "example/Calc.*", "--exclude-virtualization", ".*skip.*", "--virtualization-mode", "eligible",
      "--virtualization-analyze-only", "--virtualization-report", "analysis.json", "--virtualization-runtime-group-size", "3",
      "--require-virtualized", "example/Calc\\.locked.*", "--require-virtualized", "example/Calc\\.seal.*",
      "--floating-point-constant-fields", "--virtualize-follow-lambdas", "--virtualize-decoders",
      "--classpath", "one.jar", "--classpath", "two", "--apply-mapping", "api.map", "--apply-mapping", "lib.map",
      "--recompute-frames", "--no-string-encryption", "--no-number-obfuscation",
      "--no-string-constant-fields", "--no-number-constant-fields", "--no-rename", "--strip-kotlin-metadata",
      "--preserve-kotlin-metadata", "--application-package", "example", "--application-package", "other",
      "--verify-output", "--dry-run", "--strip-generic-signatures", "--keep-method-parameters", "--keep-debug-info")
    val command = cli.getCommand<RootCommand>().obfuscation
    val config = command.configuration()
    assertEquals("input.jar", command.input.toString())
    assertEquals("out.jar", command.io.output.toString())
    assertEquals("mapping.txt", command.io.mapping.toString())
    assertEquals("report.json", command.io.report.toString())
    assertEquals("generic", config.platform)
    assertEquals(mapOf("mode" to "second=value", "empty" to ""), config.platformOptions)
    assertEquals(-10L, config.seed)
    assertEquals(listOf("example.Keep", "example.Keep#method()V"), config.keep)
    assertEquals(listOf("excluded/.*"), config.excludeClasses)
    assertEquals(listOf("private/.*"), config.excludeResources)
    assertEquals(listOf("stable/.*"), config.excludeRenaming)
    assertEquals("hidden", config.targetPackage)
    assertTrue(config.flattenPackages)
    assertTrue(config.controlFlow)
    assertTrue(config.callIndirection)
    assertTrue(config.prelinkCalls)
    assertTrue(config.integerArithmetic)
    assertEquals(4, config.maxArithmeticOperationsPerMethod)
    assertEquals(1000, config.transformationBudget.maxInputInstructions)
    assertEquals(64, config.transformationBudget.maxInputBranches)
    assertEquals(128, config.transformationBudget.maxAddedInstructions)
    assertEquals(200, config.transformationBudget.maxGrowthPercent)
    assertEquals(48, config.transformationBudget.growthAllowanceInstructions)
    assertEquals(60000, config.transformationBudget.maxOutputCodeBytes)
    assertEquals("methods.json", config.transformationReport.toString())
    assertEquals("private.der", config.integrityPrivateKey.toString())
    assertEquals("public.der", config.integrityPublicKey.toString())
    assertEquals(com.peco2282.obfaryn.core.IntegrityKeyBinding.KEY, config.integrityKeyBinding)
    assertEquals(com.peco2282.obfaryn.core.ChainedKeys.LINEAR, config.chainedKeys)
    assertTrue(config.splitKeyMaterial)
    assertEquals(listOf("example/Calc.*"), config.virtualizeMethods)
    assertEquals(listOf(".*skip.*"), config.excludeVirtualization)
    assertEquals(VirtualizationSelectionMode.ELIGIBLE, config.virtualizationSelectionMode)
    assertTrue(config.virtualizationAnalyzeOnly)
    assertEquals("analysis.json", config.virtualizationReport.toString())
    assertEquals(3, config.virtualizationRuntimeGroupSize)
    assertEquals(listOf("example/Calc\\.locked.*", "example/Calc\\.seal.*"), config.requiredVirtualized)
    assertTrue(config.floatingPointConstantFields)
    assertTrue(config.virtualizeFollowLambdas)
    assertTrue(config.virtualizeDecoders)
    assertEquals(listOf("one.jar", "two"), config.classpath.map { it.toString() })
    assertEquals(listOf("api.map", "lib.map"), config.appliedMappings.map { it.toString() })
    assertTrue(config.recomputeFrames)
    assertFalse(config.stringEncryption)
    assertFalse(config.numberObfuscation)
    assertFalse(config.stringConstantFields)
    assertFalse(config.numberConstantFields)
    assertFalse(config.renameClasses)
    assertFalse(config.renameMethods)
    assertFalse(config.renameFields)
    assertFalse(config.stripKotlinMetadata)
    assertEquals(KotlinMetadataMode.PRESERVE, config.kotlinMetadataMode)
    assertEquals(listOf("example", "other"), config.applicationPackages)
    assertTrue(config.verifyOutput)
    assertTrue(config.dryRun)
    assertTrue(config.stripGenericSignatures)
    assertFalse(config.stripMethodParameters)
    assertFalse(config.stripDebugInfo)
  }

  @Test fun defaultsMatchExistingConfigurationAndMetadataLastFlagWins() {
    val cli = cliCommandLine()
    cli.parseArgs("input.jar")
    val defaults = cli.getCommand<RootCommand>().obfuscation.configuration()
    assertTrue(defaults.stripDebugInfo)
    assertTrue(defaults.stringEncryption)
    assertTrue(defaults.numberObfuscation)
    assertTrue(defaults.stringConstantFields)
    assertTrue(defaults.numberConstantFields)
    assertTrue(defaults.renameClasses && defaults.renameMethods && defaults.renameFields)
    assertTrue(defaults.stripMethodParameters)
    assertFalse(defaults.stripKotlinMetadata)
    assertEquals(KotlinMetadataMode.AUTO, defaults.kotlinMetadataMode)
    assertEquals(VirtualizationSelectionMode.STRICT, defaults.virtualizationSelectionMode)
    val other = cliCommandLine()
    other.parseArgs("input.jar", "--preserve-kotlin-metadata", "--strip-kotlin-metadata")
    assertTrue(other.getCommand<RootCommand>().obfuscation.configuration().stripKotlinMetadata)
  }

  @Test fun repeatedScalarOptionsKeepTheLastValueInBothInvocationStyles() {
    for (prefix in listOf(emptyList(), listOf("obfuscate"))) {
      val cli = cliCommandLine()
      val parsed = cli.parseArgs(*(prefix + listOf("input.jar", "--seed=1", "--seed=2", "-o", "one.jar", "--output=two.jar")).toTypedArray())
      val command = if (prefix.isEmpty()) cli.getCommand<RootCommand>().obfuscation
        else parsed.subcommand().commandSpec().userObject() as ObfuscateCommand
      assertEquals(2L, command.configuration().seed)
      assertEquals("two.jar", command.io.output.toString())
    }
  }

  @Test fun deobfuscateStacktraceAcceptsMappingAfterInputAndEquals() {
    val mapping = dir.resolve("mapping.txt")
    mapping.writeText("example/Original -> hidden/A\n")
    val trace = dir.resolve("stacktrace.txt")
    trace.writeText("at hidden.A.call(Unknown Source)\n")
    for (args in listOf(arrayOf("deobfuscate-stacktrace", "--mapping", mapping.toString(), trace.toString()),
      arrayOf("deobfuscate-stacktrace", trace.toString(), "--mapping=$mapping"))) {
      val result = run(*args)
      assertEquals(0, result.status, result.err)
      assertTrue(result.out.contains("example.Original.call"), result.out)
    }
  }

  @Test fun deobfuscateStacktraceRestoresExceptionHeadersAndReadsStandardInput() {
    val mapping = dir.resolve("mapping.txt")
    mapping.writeText("example/Original -> hidden/A\nexample/Failure -> hidden/B\n")
    val original = System.`in`
    try {
      System.setIn("Caused by: hidden.B: nope\n\tat app//hidden.A.call(Unknown Source)\n".byteInputStream())
      val result = run("deobfuscate-stacktrace", "--mapping", mapping.toString())
      assertEquals(0, result.status, result.err)
      assertEquals("Caused by: example.Failure: nope\n\tat app//example.Original.call(Unknown Source)\n", result.out)
    } finally {
      System.setIn(original)
    }
  }

  @Test fun completionScriptsContainOptionsEnumsFilesAndZshInitialization() {
    for (shell in listOf("bash", "zsh")) {
      val result = run("completion", shell)
      assertEquals(0, result.status, result.err)
      assertEquals("", result.err)
      for (text in listOf("--keep-debug-info", "--output", "--no-string-constant-fields", "--no-number-constant-fields",
        "strict", "eligible", "obfuscate", "deobfuscate-stacktrace", "compgen -f", "complete -F _complete_obfaryn")) {
        assertTrue(result.out.contains(text), "$shell: missing $text")
      }
      if (shell == "zsh") assertTrue(result.out.startsWith("autoload -Uz compinit bashcompinit\ncompinit\nbashcompinit\n"))
    }
  }

  private fun complete(script: Path, vararg words: String): List<String> {
    val command = """
      source "${'$'}1"
      shift
      COMP_WORDS=("${'$'}@")
      COMP_CWORD=${'$'}((${ '$' }# - 1))
      _complete_obfaryn
      printf '%s\n' "${'$'}{COMPREPLY[@]}"
    """.trimIndent()
    val process = ProcessBuilder(listOf("bash", "--noprofile", "--norc", "-c", command, "completion-test", script.toString()) + words)
      .directory(dir.toFile()).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    assertEquals(0, process.waitFor(), output)
    return output.lines().filter { it.isNotBlank() }
  }

  @Test fun generatedBashCompletionActuallyCompletesLegacyAndSubcommandInvocations() {
    val script = dir.resolve("obfaryn.bash")
    script.writeText(run("completion", "bash").out)
    input("fixture.jar")
    for (prefix in listOf(listOf("obfaryn"), listOf("obfaryn", "obfuscate"), listOf("obfaryn", "fixture.jar"))) {
      assertTrue(complete(script, *(prefix + "--keep-d").toTypedArray()).contains("--keep-debug-info"), prefix.toString())
      assertTrue(complete(script, *(prefix + listOf("--virtualization-mode", "e")).toTypedArray()).contains("eligible"), prefix.toString())
      assertTrue(complete(script, *(prefix + listOf("--output", "fix")).toTypedArray()).contains("fixture.jar"), prefix.toString())
    }
    assertTrue(complete(script, "obfaryn", "fix").contains("fixture.jar"))
    assertTrue(complete(script, "obfaryn", "obfuscate", "fix").contains("fixture.jar"))
    assertTrue(complete(script, "obfaryn", "completion", "z").contains("zsh"))
  }

  @Test fun expandProfilesRendersBuiltInBundleAndRejectsUnknownNames() {
    val expanded = expandProfiles(arrayOf("--profile", "minimal", "input.jar")).toList()
    assertTrue(expanded.containsAll(listOf("--control-flow-mode", "none", "--no-rename-classes",
      "--no-rename-methods", "--no-rename-fields")), expanded.toString())
    assertTrue(expanded.contains("input.jar"))
    assertFalse(expanded.contains("--profile"))
    // list-profiles is left untouched so the subcommand can run.
    assertArrayEquals(arrayOf("list-profiles"), expandProfiles(arrayOf("list-profiles")))
    val error = assertThrows(IllegalArgumentException::class.java) { expandProfiles(arrayOf("--profile", "nope", "input.jar")) }
    assertTrue(error.message!!.contains("Unknown profile: nope"), error.message)
  }

  @Test fun profileAppliesBuiltInDefaultsAsABaseline() {
    val cli = cliCommandLine()
    cli.parseArgs(*expandProfiles(arrayOf("--profile", "aggressive", "input.jar")))
    val config = cli.getCommand<RootCommand>().obfuscation.configuration()
    assertEquals("STRONG", config.protectionLevel.name)
    assertEquals(ControlFlowMode.DISPATCH, config.controlFlowMode)
    assertTrue(config.integerArithmetic)
    assertTrue(config.callIndirection)
    assertTrue(config.stripKotlinMetadata)
    assertTrue(config.stripParameterNames)
    assertTrue(config.stripDataClassToString)
    assertTrue(config.verifyOutput)
    assertTrue(config.renameClasses && config.renameMethods && config.renameFields)
  }

  @Test fun explicitOptionAfterProfileOverridesTheBaseline() {
    val cli = cliCommandLine()
    // aggressive expands --control-flow-mode dispatch; the explicit none after it must win.
    cli.parseArgs(*expandProfiles(arrayOf("--profile", "aggressive", "input.jar")), "--control-flow-mode", "none", "--no-rename-classes")
    val config = cli.getCommand<RootCommand>().obfuscation.configuration()
    assertEquals(ControlFlowMode.NONE, config.controlFlowMode)
    assertFalse(config.renameClasses)
    assertTrue(config.renameMethods)
    // Overriding one option keeps the rest of the profile, also the options of the same help section.
    assertEquals("STRONG", config.protectionLevel.name)
    assertTrue(config.integerArithmetic && config.callIndirection)
    assertTrue(config.stripKotlinMetadata && config.verifyOutput)
  }

  @Test fun repeatingAnOptionKeepsTheOthersOfItsHelpSection() {
    for (prefix in listOf(emptyList(), listOf("obfuscate"))) {
      val cli = cliCommandLine()
      val parsed = cli.parseArgs(*(prefix + listOf("input.jar", "--application-package", "com.example", "--protection", "strong",
        "--seed", "1", "--keep", "com.example.A", "--seed", "2", "--application-package", "com.other", "--keep", "com.example.B")).toTypedArray())
      val command = if (prefix.isEmpty()) cli.getCommand<RootCommand>().obfuscation
        else parsed.subcommand().commandSpec().userObject() as ObfuscateCommand
      val config = command.configuration()
      assertEquals("STRONG", config.protectionLevel.name)
      assertEquals(2L, config.seed)
      assertEquals(listOf("com.example", "com.other"), config.applicationPackages)
    }
  }

  @Test fun listProfilesListsBuiltInBundlesAndTheirSettings() {
    val result = run("list-profiles")
    assertEquals(0, result.status, result.err)
    for (text in listOf("minimal", "balanced", "aggressive", "protection=strong", "control-flow=dispatch", "--preset")) {
      assertTrue(result.out.contains(text), "missing $text in:\n${result.out}")
    }
  }

  @Test fun listPresetsShowPrintsEachRecipesArgumentLines() {
    val presets = preset("mine", "# a comment", "--no-rename", "--protection strong")
    val plain = run("list-presets", "--preset-dir", presets.toString())
    assertTrue(plain.out.contains("mine"), plain.out)
    assertFalse(plain.out.contains("--protection strong"), "names-only by default")
    val shown = run("list-presets", "--preset-dir", presets.toString(), "--show")
    assertTrue(shown.out.contains("--no-rename") && shown.out.contains("--protection strong"), shown.out)
    assertFalse(shown.out.contains("# a comment"), "comment lines are skipped")
  }

  @Test fun savePresetMaterializesAProfileThatCanThenBeApplied() {
    val presets = dir.resolve("saved")
    val result = run("save-preset", "agg", "--from-profile", "aggressive", "--preset-dir", presets.toString())
    assertEquals(0, result.status, result.err)
    val file = presets.resolve("agg.args")
    assertTrue(Files.exists(file))
    val body = file.readText()
    assertTrue(body.contains("--protection") && body.contains("strong"), body)
    assertTrue(body.contains("--control-flow-mode") && body.contains("dispatch"), body)
    // The saved preset applies like any other and reaches the same configuration.
    val cli = cliCommandLine()
    cli.parseArgs(*expandPresets(arrayOf("--preset-dir", presets.toString(), "--preset", "agg", "input.jar")))
    val config = cli.getCommand<RootCommand>().obfuscation.configuration()
    assertEquals("STRONG", config.protectionLevel.name)
    assertEquals(ControlFlowMode.DISPATCH, config.controlFlowMode)
  }

  @Test fun savePresetRejectsOverwriteUnknownProfileAndBadNames() {
    val presets = dir.resolve("saved2")
    assertEquals(0, run("save-preset", "p", "--from-profile", "minimal", "--preset-dir", presets.toString()).status)
    val again = run("save-preset", "p", "--from-profile", "minimal", "--preset-dir", presets.toString())
    assertNotEquals(0, again.status)
    assertTrue(again.err.contains("already exists"), again.err)
    assertEquals(0, run("save-preset", "p", "--from-profile", "minimal", "--preset-dir", presets.toString(), "--force").status)
    assertTrue(run("save-preset", "p", "--from-profile", "nope", "--preset-dir", presets.toString(), "--force").err.contains("Unknown profile"))
    assertTrue(run("save-preset", "bad/name", "--from-profile", "minimal", "--preset-dir", presets.toString()).err.contains("Invalid preset name"))
  }
}
