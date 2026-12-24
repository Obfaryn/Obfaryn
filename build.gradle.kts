import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import java.util.Properties

plugins {
  id("java")
  kotlin("jvm") version "2.4.21" apply false
  id("org.jetbrains.dokka")
}

// org.jetbrains.dokka:dokka-core:2.3.0 (no newer release exists yet) pulls in
// jackson-core/jackson-databind 2.22.2, which carry four high-severity advisories fixed in
// 2.22.3+ (DoS and ReDoS in jackson-core; unbounded type-ID retention and quadratic
// forward-reference completion in jackson-databind). Two separate resolutions need forcing:
// the root build's own plugin "classpath" configuration, and each subproject's own Dokka
// generation-time resolver configuration ("dokkaHtmlGeneratorRuntimeResolver"), which resolves
// jackson independently and is unaffected by the buildscript block below. Build-time only
// (Dokka doc generation), never part of a published or obfuscated artifact, but forcing both
// up here closes the GHSA alerts without waiting on a Dokka release.
buildscript {
  configurations.classpath {
    resolutionStrategy.force(
      "com.fasterxml.jackson.core:jackson-core:2.23.1",
      "com.fasterxml.jackson.core:jackson-databind:2.23.1"
    )
  }
}

allprojects {
  // Only the Dokka generation-time resolver needs the per-subproject force; pinning every
  // configuration would also change the jackson version each module compiles, tests and publishes
  // against (a mismatch with the declared POM for any module that uses jackson). Match just the
  // Dokka resolver configurations.
  configurations.matching { it.name.startsWith("dokka") }.configureEach {
    resolutionStrategy.force(
      "com.fasterxml.jackson.core:jackson-core:2.23.1",
      "com.fasterxml.jackson.core:jackson-databind:2.23.1"
    )
  }
}

group = "com.peco2282.obfaryn"
version = providers.gradleProperty("releaseVersion").getOrElse("0.0.0-SNAPSHOT")

val publishingSecrets = Properties().apply {
  val secretsFile = rootProject.file("secrets.properties")
  if (secretsFile.isFile) secretsFile.inputStream().use { load(it) }
}
val publishingUrlKey = if (version.toString().contains("snapshot", ignoreCase = true)) "snapshotUrl" else "releaseUrl"
// Resolve the configured remote repository URL without failing during project configuration: a
// missing or blank URL must not break ordinary development tasks (such as `test`) merely because a
// release-only secrets.properties is present. Validation is deferred to the publishing task below.
val publishingUrl: String? = (providers.gradleProperty("publishRepositoryUrl").orNull
  ?: publishingSecrets.getProperty(publishingUrlKey))?.takeIf { it.isNotBlank() }
val hasSecretsFile = rootProject.file("secrets.properties").isFile

// Platform provider modules are published to the self-hosted Maven repositories only (every release
// tag via publishAllPublicationsToDistributionRepository), never to Maven Central. Their bytecode
// rarely changes between releases, so republishing them under Central's monthly release/file quota
// would waste it; the self-hosted repositories have no such quota. The nmcp settings plugin adds
// every project to the root `nmcpAggregation` configuration (the Central deployment), so drop the
// platform projects from it here. withDependencies runs after the plugin has populated the
// configuration, so this catches the plugin-added project dependencies regardless of ordering.
val centralExcludedProjects = setOf(":platforms:paper", ":platforms:springboot", ":platforms:mc-mod")
pluginManager.withPlugin("com.gradleup.nmcp.aggregation") {
  configurations.named("nmcpAggregation") {
    withDependencies { removeIf { it is ProjectDependency && it.path in centralExcludedProjects } }
  }
}

repositories {
  mavenCentral()
}

java {
  toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

subprojects {
  group = rootProject.group
  version = rootProject.version

  plugins.withId("maven-publish") {
    extensions.configure<PublishingExtension> {
      publications.withType<MavenPublication>().configureEach {
        pom {
          name.set(project.name)
          description.set("Customizable Kotlin/JVM and Java JAR obfuscation: ${project.name}")
          url.set("https://github.com/peco2282/Obfaryn")
          licenses {
            license {
              name.set("Mozilla Public License 2.0")
              url.set("https://www.mozilla.org/en-US/MPL/2.0/")
              distribution.set("repo")
            }
          }
          developers {
            developer {
              id.set("peco2282")
              name.set("peco2282")
              url.set("https://github.com/peco2282")
            }
          }
          scm {
            url.set("https://github.com/peco2282/Obfaryn")
            connection.set("scm:git:https://github.com/peco2282/Obfaryn.git")
            developerConnection.set("scm:git:ssh://git@github.com/peco2282/Obfaryn.git")
          }
        }
      }
      repositories {
        maven {
          name = "distribution"
          url = uri(publishingUrl
            ?: rootProject.layout.buildDirectory.dir("repository").get().asFile.toURI().toString())
          if (url.scheme == "https") {
            credentials {
              username = publishingSecrets.getProperty("user") ?: providers.environmentVariable("MAVEN_USERNAME").orNull
              password = publishingSecrets.getProperty("password") ?: providers.environmentVariable("MAVEN_PASSWORD").orNull
            }
          }
        }
      }
    }
    // Deferred validation: only a task that actually publishes to the remote "distribution"
    // repository requires the URL, so a missing/blank URL fails here rather than during
    // configuration of unrelated tasks.
    tasks.withType<PublishToMavenRepository>().configureEach {
      doFirst {
        if (repository?.name == "distribution" && publishingUrl == null) {
          throw GradleException(
            if (hasSecretsFile) "secrets.properties: $publishingUrlKey is required to publish to the distribution repository"
            else "publishRepositoryUrl or secrets.properties ($publishingUrlKey) must be set to publish to the distribution repository",
          )
        }
      }
    }
    val signingKey = (publishingSecrets.getProperty("signingKey")
      ?: providers.environmentVariable("SIGNING_KEY").orNull)
      ?.takeIf { it.isNotBlank() }
    if (signingKey != null) {
      pluginManager.apply("signing")
      extensions.configure<SigningExtension> {
        useInMemoryPgpKeys(
          signingKey,
          publishingSecrets.getProperty("signingPassword")
            ?: providers.environmentVariable("SIGNING_PASSWORD").orNull,
        )
        sign(project.extensions.getByType<PublishingExtension>().publications)
      }
    }
  }

  tasks.withType<Jar>().configureEach {
    from(rootProject.file("LICENSE")) { into("META-INF") }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
  }

  val targetJava = when (name) {
    "obfaryn-gradle-plugin" -> 17 to 17
    // Platform compatibility tests are tooling, not a shipped library; paper-api itself now
    // requires JVM 21.
    "paper-test" -> 21 to 21
    "mc-mod-test" -> 21 to 21
    else -> 8 to 1.8
  }

  plugins.withId("java") {
    extensions.configure<JavaPluginExtension> {
      toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    }
    tasks.withType<JavaCompile>().configureEach {
      options.release.set(targetJava.first)
    }
  }

  plugins.withId("org.jetbrains.kotlin.jvm") {
    extensions.configure<KotlinJvmProjectExtension> {
      compilerOptions {
        languageVersion.set(KotlinVersion.KOTLIN_2_1)
        apiVersion.set(KotlinVersion.KOTLIN_2_1)
        jvmTarget.set(JvmTarget.fromTarget(targetJava.second.toString()))
        freeCompilerArgs.add("-Xjdk-release=${targetJava.first}")
      }
    }
    dependencies.add("implementation", libs.kotlin.stdlib)
  }
}

dependencies {
  testImplementation(platform(libs.junit5.bom))
  testImplementation(libs.junit.jupiter)
  testRuntimeOnly(libs.junit.platform.launcher)

  // Aggregated API docs site (published to GitHub Pages); obfaryn-cli, obfaryn-runtime and the
  // examples module are excluded as they have no public library API of their own.
  dokka(project(":obfaryn-bytecode"))
  dokka(project(":obfaryn-api"))
  dokka(project(":obfaryn-annotations"))
  dokka(project(":obfaryn-core"))
  dokka(project(":obfaryn-standard"))
  dokka(project(":obfaryn-transformer"))
  dokka(project(":obfaryn-gradle-plugin"))
  dokka(project(":platforms:paper"))
  dokka(project(":platforms:springboot"))
  dokka(project(":platforms:mc-mod"))
}

tasks.test {
  useJUnitPlatform()
}
