package com.peco2282.obfaryn.gradle

import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.api.protection.ControlFlowMode
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

class ObfarynPluginTest {
  @TempDir lateinit var dir: Path

  @Test fun apiOnlyPackageProvidersWorkInKotlinAndGroovyBuilds() {
    for (kotlin in listOf(true, false)) {
      val project = dir.resolve(if (kotlin) "kotlin" else "groovy")
      Files.createDirectories(project)
      Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'sample'")
      val jars = System.getProperty("obfaryn.test.extensionClasspath").split(java.io.File.pathSeparator)
      jars.forEachIndexed { index, path -> Files.copy(Path.of(path), project.resolve("extension-$index.jar")) }
      val files = jars.indices.joinToString(", ") { "\"extension-$it.jar\"" }
      val configuration = if (kotlin) """
        plugins { java; id("com.peco2282.obfaryn") }
        dependencies { obfarynPlatform(files($files)) }
        obfaryn {
          useDefaultPackage = false
          packageIds = listOf("example-padding")
          reports { methods = "build/methods.json" }
          rules { method("example/.*") { feature("example:padding", false) } }
          pipeline { check(this["example-padding"] != null); check(this["rename"] == null) }
        }
      """ else """
        plugins { id 'java'; id 'com.peco2282.obfaryn' }
        dependencies { obfarynPlatform files($files) }
        obfaryn {
          useDefaultPackage = false
          packageIds = ['example-padding']
          reports { methods = 'build/methods.json' }
          rules { method('example/.*') { feature('example:padding', false) } }
          pipeline { assert it['example-padding'] != null; assert it['rename'] == null }
        }
      """
      Files.writeString(project.resolve(if (kotlin) "build.gradle.kts" else "build.gradle"), configuration.trimIndent())
      val source = project.resolve("src/main/java/example/Main.java")
      Files.createDirectories(source.parent)
      Files.writeString(source, "package example; public class Main { public static int answer() { return 7; } }")
      val build = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
        .withArguments("obfuscateJar", "--stacktrace").build()
      assertTrue(build.output.contains("Obfaryn example-padding"), build.output)
      assertFalse(build.output.contains("Obfaryn string-encryption"), build.output)
      assertTrue(Files.readString(project.resolve("build/methods.json")).contains("feature-policy:example:padding"))
      java.net.URLClassLoader(arrayOf(project.resolve("build/libs/sample-obfuscated.jar").toUri().toURL()), null).use {
        assertEquals(7, it.loadClass("example.Main").getMethod("answer").invoke(null))
      }
    }
  }

  @Test fun listObfarynExtensionsReportsProvidersWithoutObfuscating() {
    Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"sample\"")
    val jars = System.getProperty("obfaryn.test.extensionClasspath").split(java.io.File.pathSeparator)
    jars.forEachIndexed { index, path -> Files.copy(Path.of(path), dir.resolve("extension-$index.jar")) }
    val files = jars.indices.joinToString(", ") { "\"extension-$it.jar\"" }
    Files.writeString(dir.resolve("build.gradle.kts"), """
      plugins { id("com.peco2282.obfaryn") }
      dependencies { obfarynPlatform(files($files)) }
    """.trimIndent())
    val build = GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath()
      .withArguments("listObfarynExtensions", "--stacktrace").build()
    assertTrue(build.output.contains("example - Example framework"), build.output)
    assertTrue(build.output.contains("example-padding"), build.output)
    assertFalse(Files.exists(dir.resolve("build/libs")))
  }

  @Test fun obfarynProfilesListsBuiltInAndRegisteredProfilesWithoutObfuscating() {
    Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"sample\"")
    Files.writeString(dir.resolve("build.gradle.kts"), """
      plugins { id("com.peco2282.obfaryn") }
      obfaryn { registerProfile("my-bundle") { profile = "balanced" } }
    """.trimIndent())
    val build = GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath()
      .withArguments("obfarynProfiles", "--stacktrace").build()
    for (name in listOf("minimal", "balanced", "aggressive", "my-bundle")) {
      assertTrue(build.output.contains(name), build.output)
    }
    assertFalse(Files.exists(dir.resolve("build/libs")))
  }

  @Test fun outputBlockAliasesVerifyAndReproducibleToFlatProperties() {
    val project = ProjectBuilder.builder().build()
    project.plugins.apply(ObfarynPlugin::class.java)
    val ext = project.extensions.getByType(ObfarynExtension::class.java)
    // Nested writes reach the flat backing...
    ext.output { it.verify = true; it.reproducible = false }
    assertTrue(ext.verifyOutput)
    assertFalse(ext.reproducible)
    // ...and the flat properties are visible through the nested view.
    ext.verifyOutput = false
    ext.reproducible = true
    assertFalse(ext.output.verify)
    assertTrue(ext.output.reproducible)
  }

  @Test fun loadsPaperFromDedicatedClasspath() {
    Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"sample\"")
    val jars = System.getProperty("obfaryn.test.paperClasspath").split(java.io.File.pathSeparator)
    jars.forEachIndexed { index, path -> Files.copy(Path.of(path), dir.resolve("platform-$index.jar")) }
    val files = jars.indices.joinToString(", ") { "\"platform-$it.jar\"" }
    val script = dir.resolve("build.gradle.kts")
    Files.writeString(script, """
      plugins { java; id("com.peco2282.obfaryn") }
      dependencies { obfarynPlatform(files($files)) }
      obfaryn { platform = "paper" }
      tasks.register("checkPlatformIsolation") {
        doLast {
          check(configurations.compileClasspath.get().files.isEmpty())
          check(configurations.runtimeClasspath.get().files.isEmpty())
        }
      }
    """.trimIndent())
    val source = dir.resolve("src/main/java/example/App.java")
    Files.createDirectories(source.parent)
    Files.writeString(source, "package example; public class App { public String hello() { return \"secret\"; } }")
    val descriptor = dir.resolve("src/main/resources/plugin.yml")
    Files.createDirectories(descriptor.parent)
    Files.writeString(descriptor, "name: Sample\nversion: 1\nmain: example.App\n")
    val runner = GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath()
    runner.withArguments("obfuscateJar", "checkPlatformIsolation", "--stacktrace").build()
    JarFile(dir.resolve("build/libs/sample-obfuscated.jar").toFile()).use { jar ->
      assertNotNull(jar.getJarEntry("example/App.class"))
      assertNotNull(jar.getJarEntry("plugin.yml"))
      assertFalse(jar.entries().asSequence().any { it.name.startsWith("com/peco2282/obfaryn/platform/") })
    }
    // A subsequent build without the dependency must not retain the provider.
    Files.writeString(script, Files.readString(script).replace("obfarynPlatform(files($files))", ""))
    assertTrue(runner.withArguments("obfuscateJar", "--stacktrace").buildAndFail().output.contains("Unknown platform: paper"))
  }

  @Test fun nestedOptionsShareLegacyValues() {
    val extension = ProjectBuilder.builder().build()
      .extensions.create("obfaryn", ObfarynExtension::class.java)
    extension.string { it.enabled = false; it.includeConstantFields = false }
    extension.number { it.enabled = false }
    extension.metadata {
      it.stripDebugInfo = false
      it.stripKotlinMetadata = true
      it.kotlinMetadataMode = "preserve"
      it.stripGenericSignatures = true
      it.stripMethodParameters = false
    }
    assertFalse(extension.stringEncryption)
    assertFalse(extension.numberObfuscation)
    assertFalse(extension.stripDebugInfo)
    assertTrue(extension.stripKotlinMetadata)
    assertEquals("preserve", extension.kotlinMetadataMode)
    assertTrue(extension.stripGenericSignatures)
    assertFalse(extension.stripMethodParameters)
    extension.stringEncryption = true
    extension.stripDebugInfo = true
    assertTrue(extension.string.enabled)
    assertTrue(extension.metadata.stripDebugInfo)
    extension.calls { it.enabled = true; it.prelink = true }
    extension.arithmetic { it.enabled = true; it.maxOperationsPerMethod = 4 }
    extension.reports { it.methods = "methods.json"; it.virtualization = "vm.json" }
    extension.controlFlow { it.mode = "NONE" }
    assertTrue(extension.callIndirection)
    assertTrue(extension.prelinkCalls)
    assertTrue(extension.integerArithmetic)
    assertEquals(4, extension.maxArithmeticOperationsPerMethod)
    assertEquals("methods.json", extension.transformationReport)
    assertEquals("vm.json", extension.virtualization.report)
    extension.exclude { it.classes = listOf("a/.*"); it.resources = listOf("r/.*"); it.renaming = listOf("k/.*") }
    extension.annotations { it.keepObfaryn = true; it.keep = listOf("a.Keep"); it.strip = listOf("a.Strip") }
    extension.integrity {
      it.privateKey = "priv.pem"; it.publicKey = "pub.pem"
      it.keyBinding = "key"; it.chainedKeys = "linear"; it.splitKeyMaterial = true
    }
    extension.applyMapping { it.from("api.mapping.txt"); it.from("lib.mapping.txt") }
    assertEquals(listOf("a/.*"), extension.excludeClasses)
    assertEquals(listOf("r/.*"), extension.excludeResources)
    assertEquals(listOf("k/.*"), extension.excludeRenaming)
    assertTrue(extension.keepObfuscationAnnotations)
    assertEquals(listOf("a.Keep"), extension.keepAnnotations)
    assertEquals(listOf("a.Strip"), extension.stripAnnotations)
    assertEquals("priv.pem", extension.integrityPrivateKey)
    assertEquals("pub.pem", extension.integrityPublicKey)
    assertEquals("key", extension.integrityKeyBinding)
    assertEquals("linear", extension.chainedKeys)
    assertTrue(extension.splitKeyMaterial)
    assertEquals(listOf("api.mapping.txt", "lib.mapping.txt"), extension.appliedMappings)
    // Flat writes are visible through the blocks too (same backing values).
    extension.excludeClasses = listOf("b/.*")
    assertEquals(listOf("b/.*"), extension.exclude.classes)
    assertEquals("none", extension.controlFlowMode)
    extension.prelinkCalls = false
    extension.integerArithmetic = false
    extension.transformationReport = "other.json"
    assertFalse(extension.calls.prelink)
    assertFalse(extension.arithmetic.enabled)
    assertEquals("other.json", extension.reports.methods)
    assertThrows(IllegalArgumentException::class.java) { extension.controlFlow { it.mode = "invalid" } }
    extension.rules { rules ->
      rules.method("example/.*") { rule ->
        rule.calls = false
        rule.controlFlow = "light"
        rule.performance { it.maxAddedInstructions = 64; it.growthAllowanceInstructions = 48 }
      }
    }
    val rule = extension.protectionRules.single()
    assertEquals(mapOf(BodyFeature.CALLS to false), rule.features)
    assertEquals(ControlFlowMode.LIGHT, rule.controlFlow)
    assertEquals(64, rule.budget!!.maxAddedInstructions)
    assertEquals(48, rule.budget!!.growthAllowanceInstructions)
    assertNull(rule.budget!!.maxInputInstructions)
    assertThrows(IllegalArgumentException::class.java) {
      extension.rules { it.method("[") { rule -> rule.calls = false } }
    }
    assertEquals(1, extension.protectionRules.size)
  }

  @Test fun profilesApplyRecommendedDefaultsAndStayOverridable() {
    fun extension() = ProjectBuilder.builder().build().extensions.create("obfaryn", ObfarynExtension::class.java)

    // minimal: literal hiding only, no renaming or structural change.
    extension().apply {
      profile = "minimal"
      assertTrue(stringEncryption); assertTrue(numberObfuscation)
      assertFalse(rename.classes); assertFalse(rename.methods); assertFalse(rename.fields)
      assertFalse(integerArithmetic); assertFalse(callIndirection)
      assertEquals("none", controlFlowMode)
      assertEquals("standard", protection)
    }
    // aggressive: strong protection with the full OSS pass set.
    extension().apply {
      profile = "aggressive"
      assertEquals("strong", protection)
      assertTrue(rename.classes); assertTrue(integerArithmetic); assertTrue(callIndirection)
      assertEquals("dispatch", controlFlowMode); assertTrue(verifyOutput)
      // Readability stripping is on by default only under aggressive.
      assertTrue(stripKotlinMetadata); assertTrue(stripParameterNames)
    }
    // The other profiles leave readability stripping at its opt-in default.
    extension().apply { profile = "balanced"; assertFalse(stripKotlinMetadata); assertFalse(stripParameterNames) }
    // A profile is a baseline: options set after it win.
    extension().apply {
      profile = "aggressive"
      callIndirection = false
      rename.classes = false
      assertFalse(callIndirection); assertFalse(rename.classes)
      assertEquals("strong", protection) // untouched options keep the profile's value
    }
    // Case-insensitive; null and "none" select nothing.
    extension().apply { profile = "BALANCED"; assertTrue(integerArithmetic) }
    extension().apply { profile = "none"; assertFalse(integerArithmetic) }
    // An unknown name fails with the available names listed.
    val unknown = assertThrows(IllegalArgumentException::class.java) { extension().profile = "nope" }
    assertTrue(unknown.message!!.contains("aggressive") && unknown.message!!.contains("balanced"), unknown.message)

    // registerProfile adds a resolvable name; a built-in name cannot be redefined.
    extension().apply {
      registerProfile("api-only") { it.rename.methods = false; it.targetPackage = "hidden" }
      profile = "api-only"
      assertFalse(rename.methods); assertEquals("hidden", targetPackage)
    }
    assertThrows(IllegalArgumentException::class.java) {
      extension().registerProfile("balanced") { }
    }

    // A custom profile may compose a built-in as its own baseline and then override specifics —
    // this is exactly the documented "paper-plugin" recipe (README "Profiles"), kept in step here so
    // the documented bundle cannot silently drift from what the plugin actually produces.
    extension().apply {
      registerProfile("paper-plugin") {
        it.profile = "balanced"        // compose the balanced bundle as a baseline
        it.platform = "paper"
        it.callIndirection = false     // no extra indirection on per-tick / per-packet paths
        it.controlFlowMode = "none"    // keep hot loops cheap
      }
      profile = "paper-plugin"
      // balanced's baseline survives where paper-plugin did not override it...
      assertTrue(rename.classes); assertTrue(rename.methods); assertTrue(rename.fields)
      assertTrue(stringEncryption); assertTrue(numberObfuscation); assertTrue(integerArithmetic)
      assertEquals("standard", protection); assertTrue(verifyOutput)
      // ...and the paper-plugin overrides win over balanced's values.
      assertFalse(callIndirection)           // balanced already leaves this off; made explicit
      assertEquals("none", controlFlowMode)  // balanced used "inherit"; overridden to "none"
      assertEquals("paper", platform)
    }
  }

  @Test fun profileSelectsDefaultsThroughTheGroovyAndKotlinDsl() {
    for (kotlin in listOf(true, false)) {
      val project = dir.resolve(if (kotlin) "k" else "g")
      Files.createDirectories(project)
      Files.writeString(project.resolve(if (kotlin) "settings.gradle.kts" else "settings.gradle"), "rootProject.name = \"sample\"")
      val build = if (kotlin) """
        plugins { java; id("com.peco2282.obfaryn") }
        obfaryn {
          platform = "generic"
          applicationPackages = listOf("example")
          profile = "aggressive"
          rename { classes = false } // overrides the profile
        }
      """ else """
        plugins { id 'java'; id 'com.peco2282.obfaryn' }
        obfaryn {
          platform = 'generic'
          applicationPackages = ['example']
          profile = 'aggressive'
          rename { classes = false }
        }
      """
      Files.writeString(project.resolve(if (kotlin) "build.gradle.kts" else "build.gradle"), build.trimIndent())
      val source = project.resolve("src/main/java/example/App.java")
      Files.createDirectories(source.parent)
      Files.writeString(source, "package example; public class App { public static String message() { return \"Secret\"; } public static int sh(int a, int b) { return a << b; } }")
      val result = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
        .withArguments("obfuscateJar", "--stacktrace").build()
      // "aggressive" turns on integer arithmetic and control flow; the run reports them.
      assertTrue(result.output.contains("Obfaryn integer-arithmetic"), result.output)
      val output = project.resolve("build/libs/sample-obfuscated.jar")
      JarFile(output.toFile()).use { jar ->
        val text = String(jar.getInputStream(jar.getJarEntry("example/App.class")).readBytes(), Charsets.ISO_8859_1)
        assertFalse(text.contains("Secret"), "strings should be encrypted under the profile")
      }
      java.net.URLClassLoader(arrayOf(output.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use {
        // rename.classes=false override held, so the class keeps its name and still runs.
        assertEquals("Secret", it.loadClass("example.App").getMethod("message").invoke(null))
        assertEquals(1 shl 3, it.loadClass("example.App").getMethod("sh", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(null, 1, 3))
      }
    }
  }

  @Test fun appliedMappingsResolveAgainstProjectAndReachConfiguration() {
    val project = ProjectBuilder.builder().build()
    val extension = project.extensions.create("obfaryn", ObfarynExtension::class.java)
    extension.appliedMappings = listOf("api.mapping.txt", "lib/mapping.txt")
    val config = extension.toObfuscationConfig(project, emptyList())
    assertEquals(
      listOf(project.file("api.mapping.txt").toPath(), project.file("lib/mapping.txt").toPath()),
      config.appliedMappings,
    )
  }

  @Test fun numberFloatingPointFieldsMapsIntoTheConfig() {
    val project = ProjectBuilder.builder().build()
    val extension = project.extensions.create("obfaryn", ObfarynExtension::class.java)
    assertFalse(extension.toObfuscationConfig(project, emptyList()).floatingPointConstantFields)
    extension.number { it.floatingPointFields = true }
    assertTrue(extension.toObfuscationConfig(project, emptyList()).floatingPointConstantFields)
  }

  @Test fun integrityKeyBindingMapsCaseInsensitivelyAndRejectsUnknown() {
    val project = ProjectBuilder.builder().build()
    val extension = project.extensions.create("obfaryn", ObfarynExtension::class.java)
    assertEquals(com.peco2282.obfaryn.core.IntegrityKeyBinding.OFF,
      extension.toObfuscationConfig(project, emptyList()).integrityKeyBinding)
    extension.integrityKeyBinding = "Key"
    assertEquals(com.peco2282.obfaryn.core.IntegrityKeyBinding.KEY,
      extension.toObfuscationConfig(project, emptyList()).integrityKeyBinding)
    extension.integrityKeyBinding = "nonsense"
    assertThrows(IllegalStateException::class.java) { extension.toObfuscationConfig(project, emptyList()) }
  }

  @Test fun chainedKeysMapsCaseInsensitivelyAndRejectsUnknown() {
    val project = ProjectBuilder.builder().build()
    val extension = project.extensions.create("obfaryn", ObfarynExtension::class.java)
    assertEquals(com.peco2282.obfaryn.core.ChainedKeys.OFF,
      extension.toObfuscationConfig(project, emptyList()).chainedKeys)
    extension.chainedKeys = "Linear"
    assertEquals(com.peco2282.obfaryn.core.ChainedKeys.LINEAR,
      extension.toObfuscationConfig(project, emptyList()).chainedKeys)
    extension.chainedKeys = "dominator"
    assertThrows(IllegalStateException::class.java) { extension.toObfuscationConfig(project, emptyList()) }
    extension.chainedKeys = "nonsense"
    assertThrows(IllegalStateException::class.java) { extension.toObfuscationConfig(project, emptyList()) }
  }

  @Test fun splitKeyMaterialDefaultsOffAndMapsThrough() {
    val project = ProjectBuilder.builder().build()
    val extension = project.extensions.create("obfaryn", ObfarynExtension::class.java)
    assertFalse(extension.toObfuscationConfig(project, emptyList()).splitKeyMaterial)
    extension.splitKeyMaterial = true
    assertTrue(extension.toObfuscationConfig(project, emptyList()).splitKeyMaterial)
  }

  @Test fun externalizeDefaultsOffAndMapsThroughTheStringAndNumberBlocks() {
    val project = ProjectBuilder.builder().build()
    val extension = project.extensions.create("obfaryn", ObfarynExtension::class.java)
    extension.toObfuscationConfig(project, emptyList()).let {
      assertFalse(it.externalizeStrings); assertFalse(it.externalizeNumbers)
    }
    extension.string { it.externalize = true }
    extension.number { it.externalize = true }
    extension.toObfuscationConfig(project, emptyList()).let {
      assertTrue(it.externalizeStrings); assertTrue(it.externalizeNumbers)
    }
  }

  @Test fun nestedDslConfiguresTransformationsAndOutputPaths() {
    Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"sample\"")
    Files.writeString(dir.resolve("build.gradle.kts"), """
      import com.peco2282.obfaryn.api.transformer.StringEncryptionResult
      import com.peco2282.obfaryn.api.transformer.StringEncryptionCodec
      import com.peco2282.obfaryn.transformer.XorStringEncryptionCodec
      import java.util.Random
      import com.peco2282.obfaryn.api.ObfuscationContext
      import com.peco2282.obfaryn.api.transformer.Transformer
      import com.peco2282.obfaryn.core.Obfuscator
      plugins { java; id("com.peco2282.obfaryn") }
      check(Obfuscator::class.java.name == "com.peco2282.obfaryn.core.Obfuscator")
      tasks.withType<JavaCompile>().configureEach { options.compilerArgs.add("-parameters") }
      obfaryn {
        platform = "generic"
        seed = 4L
        applicationPackages = listOf("example")
        protection = "strong"
        controlFlow { mode = "none" }
        calls { enabled = true; prelink = true }
        arithmetic { enabled = true; maxOperationsPerMethod = 4 }
        reports { methods = "build/method-decisions.json" }
        rules {
          method("example/.*") {
            calls = false
            controlFlow = "light"
            performance { maxAddedInstructions = 256; maxGrowthPercent = 300; growthAllowanceInstructions = 48 }
          }
        }
        performance { maxAddedInstructions = 256; maxGrowthPercent = 300; growthAllowanceInstructions = 48 }
        pipeline {
          add(object : Transformer {
            override val id = "custom-marker"
            override val before = setOf("string-encryption")
            override val requiresFrameRecomputation = true
            override fun transform(context: ObfuscationContext) {
              project.file("pipeline-used").writeText("yes")
            }
          })
        }
        string {
          enabled = true
          includeConstantFields = false
          random = Random(12)
          strategy = object : StringEncryptionCodec by XorStringEncryptionCodec() {
            override fun encrypt(value: String, key: Int): StringEncryptionResult {
              project.file("strategy-used").writeText("yes")
              return XorStringEncryptionCodec().encrypt(value, key)
            }
          }
        }
        number { enabled = false; includeConstantFields = false }
        metadata {
          stripDebugInfo = false
          kotlinMetadataMode = "preserve"
          stripGenericSignatures = true
          stripMethodParameters = true
        }
        rename { classes = false; methods = false; fields = false }
        output {
          directory = "build/protected jars"
          fileName = "release.jar"
          mapping = "build/maps/release.txt"
        }
      }
    """.trimIndent())
    val source = dir.resolve("src/main/java/example/App.java")
    Files.createDirectories(source.parent)
    Files.writeString(source, """
      package example;
      public class App<T> {
        public static final String TEXT = "field secret";
        public static String message(String input) { return "method secret"; }
      }
    """.trimIndent())
    val runner = GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath()
      .withArguments("help", "--stacktrace")
    runner.build()
    assertFalse(Files.exists(dir.resolve("build/protected jars/release.jar")))
    assertFalse(Files.exists(dir.resolve("build/maps/release.txt")))
    assertFalse(Files.exists(dir.resolve("strategy-used")))
    assertFalse(Files.exists(dir.resolve("pipeline-used")))
    runner.withArguments("obfuscateJar", "--stacktrace")
    val transformed = runner.build()
    assertFalse(transformed.output.contains("Obfaryn control-flow:"), transformed.output)
    val output = dir.resolve("build/protected jars/release.jar")
    assertTrue(Files.exists(output))
    assertTrue(Files.exists(dir.resolve("build/maps/release.txt")))
    assertTrue(Files.exists(dir.resolve("strategy-used")))
    assertTrue(Files.exists(dir.resolve("pipeline-used")))
    assertTrue(Files.exists(dir.resolve("build/method-decisions.json")))
    assertTrue(Files.readString(dir.resolve("build/method-decisions.json")).contains("feature-policy:callIndirection"))
    assertFalse(Files.exists(dir.resolve("build/libs/sample-obfuscated.jar")))
    JarFile(output.toFile()).use { jar ->
      val bytes = jar.getInputStream(jar.getJarEntry("example/App.class")).readBytes()
      val text = String(bytes, Charsets.ISO_8859_1)
      assertTrue(text.contains("field secret"))
      assertFalse(text.contains("method secret"))
      assertTrue(text.contains("SourceFile"))
    }
    java.net.URLClassLoader(arrayOf(output.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
      val type = loader.loadClass("example.App")
      assertEquals(0, type.typeParameters.size)
      val method = type.getMethod("message", String::class.java)
      assertFalse(method.parameters.single().isNamePresent)
      assertEquals("method secret", method.invoke(null, "ignored"))
    }
    val script = dir.resolve("build.gradle.kts")
    Files.writeString(script, Files.readString(script).replace(
      "directory = \"build/protected jars\"", "file = \"build/explicit/output.jar\""))
    runner.build()
    assertTrue(Files.exists(dir.resolve("build/explicit/output.jar")))
  }

  @Test fun groovyDslAcceptsNestedBlocks() {
    Files.writeString(dir.resolve("settings.gradle"), "rootProject.name = 'sample'")
    Files.writeString(dir.resolve("build.gradle"), """
      plugins { id 'java'; id 'com.peco2282.obfaryn' }
      obfaryn {
        platform = 'generic'
        applicationPackages = ['example']
        protection = 'strong'
        controlFlow { mode = 'none' }
        calls { enabled = true; prelink = true }
        arithmetic { enabled = true; maxOperationsPerMethod = 4 }
        reports { methods = 'build/methods.json' }
        rules {
          method('example/.*') {
            calls = false
            controlFlow = 'none'
            performance { maxAddedInstructions = 64; growthAllowanceInstructions = 48 }
          }
        }
        string { enabled = false; includeConstantFields = false }
        number { enabled = false }
        metadata { stripDebugInfo = false }
        exclude { classes = ['nonexistent/.*']; resources = ['nothing/.*'] }
        annotations { keep = ['example.Keep']; strip = ['example.Strip'] }
        output { directory = 'build/secure'; fileName = 'app.jar' }
      }
    """.trimIndent())
    GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath()
      .withArguments("obfuscateJar", "--stacktrace").build()
    assertTrue(Files.exists(dir.resolve("build/secure/app.jar")))
    assertTrue(Files.exists(dir.resolve("build/secure/app.mapping.txt")))
    assertTrue(Files.exists(dir.resolve("build/methods.json")))
  }

  @Test fun outputCannotOverwriteTheInputOrMapping() {
    Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"sample\"")
    val script = dir.resolve("build.gradle.kts")
    Files.writeString(script, """
      plugins { java; id("com.peco2282.obfaryn") }
      obfaryn { output { file = "build/libs/sample.jar" } }
    """.trimIndent())
    val runner = GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath()
      .withArguments("obfuscateJar", "--stacktrace")
    assertTrue(runner.buildAndFail().output.contains("must use different paths"))
    JarFile(dir.resolve("build/libs/sample.jar").toFile()).use { jar ->
      assertNotNull(jar.getJarEntry("META-INF/MANIFEST.MF"))
    }
    Files.writeString(script, """
      plugins { java; id("com.peco2282.obfaryn") }
      obfaryn { output { file = "build/result.jar"; mapping = "build/result.jar" } }
    """.trimIndent())
    assertTrue(runner.buildAndFail().output.contains("must use different paths"))
    assertFalse(Files.exists(dir.resolve("build/result.jar")))
  }

  @Test fun producesObfuscatedJarAndMapping() {
    val parentSource = dir.resolve("dependency-src/dep/Parent.java")
    Files.createDirectories(parentSource.parent)
    Files.writeString(parentSource, "package dep; public class Parent { public String inherited() { return \"parent\"; } }")
    val parentClasses = dir.resolve("dependency-classes")
    Files.createDirectories(parentClasses)
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "-d", parentClasses.toString(), parentSource.toString()))
    val dependency = dir.resolve("dependency.jar")
    JarOutputStream(Files.newOutputStream(dependency)).use { jar ->
      jar.putNextEntry(JarEntry("dep/Parent.class"))
      jar.write(Files.readAllBytes(parentClasses.resolve("dep/Parent.class")))
      jar.closeEntry()
    }
    Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"sample\"")
    Files.writeString(dir.resolve("build.gradle.kts"), """
      plugins {
        java
        id("com.peco2282.obfaryn")
      }
      dependencies { compileOnly(files("dependency.jar")) }
      obfaryn {
        platform = "generic"
        seed = 4L
        recomputeFrames = false
        rename { classes = true; methods = true; fields = true }
      }
    """.trimIndent())
    val source = dir.resolve("src/main/java/example/App.java")
    Files.createDirectories(source.parent)
    Files.writeString(source, "package example; public class App { public static String message() { return \"Secret\"; } }")
    Files.writeString(source.parent.resolve("Child.java"),
      "package example; public class Child extends dep.Parent { @Override public String inherited() { return super.inherited(); } public String own() { return \"own\"; } }")
    val result = GradleRunner.create().withProjectDir(dir.toFile()).withArguments("obfuscateJar", "--stacktrace")
      .withPluginClasspath().build()
    assertTrue(result.output.contains("BUILD SUCCESSFUL"))
    val output = dir.resolve("build/libs/sample-obfuscated.jar")
    assertTrue(Files.exists(output))
    val mapping = dir.resolve("build/libs/sample-obfuscated.mapping.txt")
    assertTrue(Files.exists(mapping))
    assertTrue(Files.readString(mapping).contains("example/Child.own()Ljava/lang/String; ->"))
    assertFalse(Files.readString(mapping).contains("example/Child.inherited()Ljava/lang/String; ->"))
    JarFile(output.toFile()).use { jar ->
      val contents = jar.entries().asSequence().filter { it.name.endsWith(".class") }
        .flatMap { jar.getInputStream(it).readBytes().asSequence() }.toList().toByteArray()
      assertFalse(String(contents, Charsets.ISO_8859_1).contains("Secret"))
    }
  }

  @Test fun smokeTestTaskRunsTheObfuscatedJarInKotlinAndGroovyBuilds() {
    for (kotlin in listOf(true, false)) {
      val project = dir.resolve(if (kotlin) "smoke-k" else "smoke-g")
      Files.createDirectories(project)
      Files.writeString(project.resolve(if (kotlin) "settings.gradle.kts" else "settings.gradle"), "rootProject.name = \"sample\"")
      // String encryption stays on so the "ok" literal is decrypted at runtime by the obfuscated
      // class; the entry point keeps its name (apps keep their launcher) so the smoke run can find it.
      val build = if (kotlin) """
        plugins { java; id("com.peco2282.obfaryn") }
        obfaryn {
          platform = "generic"
          applicationPackages = listOf("example")
          stringEncryption = true
          numberObfuscation = true
          rename { classes = false; methods = false }
          smokeTest { mainClass = "example.Main"; args = listOf("ok") }
        }
      """ else """
        plugins { id 'java'; id 'com.peco2282.obfaryn' }
        obfaryn {
          platform = 'generic'
          applicationPackages = ['example']
          stringEncryption = true
          numberObfuscation = true
          rename { classes = false; methods = false }
          smokeTest { mainClass = 'example.Main'; args = ['ok'] }
        }
      """
      Files.writeString(project.resolve(if (kotlin) "build.gradle.kts" else "build.gradle"), build.trimIndent())
      val source = project.resolve("src/main/java/example/Main.java")
      Files.createDirectories(source.parent)
      // Exits non-zero unless the argument round-trips through an obfuscated string literal, so the
      // smoke run only passes if the obfuscated classes actually load, verify and execute correctly.
      Files.writeString(source, """
        package example;
        public class Main {
          static String token() { return "ok"; }
          public static void main(String[] args) {
            if (args.length != 1 || !token().equals(args[0])) System.exit(3);
            System.out.println("SMOKE-OK");
          }
        }
      """.trimIndent())
      val result = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
        .withArguments("smokeTestObfuscatedJar", "--stacktrace").build()
      assertEquals(org.gradle.testkit.runner.TaskOutcome.SUCCESS,
        result.task(":smokeTestObfuscatedJar")?.outcome, result.output)
      assertTrue(result.output.contains("SMOKE-OK"), result.output)
    }
  }

  @Test fun smokeTestTaskIsSkippedWithoutAMainClass() {
    val project = dir.resolve("smoke-skip")
    Files.createDirectories(project)
    Files.writeString(project.resolve("settings.gradle.kts"), "rootProject.name = \"sample\"")
    Files.writeString(project.resolve("build.gradle.kts"), """
      plugins { java; id("com.peco2282.obfaryn") }
      obfaryn { platform = "generic"; applicationPackages = listOf("example") }
    """.trimIndent())
    val source = project.resolve("src/main/java/example/Lib.java")
    Files.createDirectories(source.parent)
    Files.writeString(source, "package example; public class Lib { public static int answer() { return 42; } }")
    val result = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
      .withArguments("smokeTestObfuscatedJar", "--stacktrace").build()
    assertEquals(org.gradle.testkit.runner.TaskOutcome.SKIPPED,
      result.task(":smokeTestObfuscatedJar")?.outcome, result.output)
  }

  @Test fun obfuscateJarBuildsSiblingRuntimeOnlyDependencyFirst() {
    // PV-d0a2b6c08c5f: a `runtimeOnly` sibling project is on the runtime classpath the engine reads
    // but is not needed to compile or jar the root, so nothing forces :lib:jar to build before
    // obfuscateJar unless the dependency configuration is a declared task input. Without that wiring
    // obfuscateJar reads a missing/stale sibling JAR; with it, :lib:jar runs first.
    Files.writeString(dir.resolve("settings.gradle.kts"),
      "rootProject.name = \"sample\"\ninclude(\":lib\")")
    Files.writeString(dir.resolve("build.gradle.kts"), """
      plugins { java; id("com.peco2282.obfaryn") }
      dependencies { runtimeOnly(project(":lib")) }
      obfaryn {
        platform = "generic"
        seed = 4L
        rename { classes = true; methods = true; fields = true }
      }
    """.trimIndent())
    val app = dir.resolve("src/main/java/example/App.java")
    Files.createDirectories(app.parent)
    Files.writeString(app, "package example; public class App { public static String message() { return \"hi\"; } }")

    val lib = dir.resolve("lib")
    Files.writeString(lib.resolve("build.gradle.kts").also { Files.createDirectories(it.parent) }, "plugins { java }")
    val helper = lib.resolve("src/main/java/lib/Helper.java")
    Files.createDirectories(helper.parent)
    Files.writeString(helper, "package lib; public class Helper { public static int v() { return 1; } }")

    val result = GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath()
      .withArguments("obfuscateJar", "--stacktrace").build()
    assertTrue(result.output.contains("BUILD SUCCESSFUL"), result.output)
    // The sibling JAR the runtime classpath points at was built before obfuscateJar read it.
    assertEquals(org.gradle.testkit.runner.TaskOutcome.SUCCESS,
      result.task(":lib:jar")?.outcome, result.output)
    assertTrue(Files.exists(dir.resolve("build/libs/sample-obfuscated.jar")), result.output)
  }
}
