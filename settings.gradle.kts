import java.util.Properties

rootProject.name = "Obfaryn"

pluginManagement {
  repositories {
    mavenLocal()
    gradlePluginPortal()
  }
  // Pinned once here so every module (root included) applying these plugins without an explicit
  // version resolves to the same one; applying the same plugin id at two different versions across
  // the project hierarchy is what breaks Dokka's aggregation.
  plugins {
    id("org.jetbrains.dokka") version "2.3.0"
    id("org.jetbrains.dokka-javadoc") version "2.3.0"
    id("me.champeau.jmh") version "0.7.4"
  }
}

// Uploads existing maven-publish publications (from build.gradle.kts) to Sonatype's Central
// Portal; does not create publications or apply maven-publish itself. Credentials: CENTRAL_USERNAME
// / CENTRAL_PASSWORD env vars, or centralUsername / centralPassword in (gitignored) secrets.properties
// -- the same Central Portal user token used for the existing distribution publish, not your login
// password. Run `./gradlew nmcpPublishAggregationToCentralPortal` to upload (USER_MANAGED: release it
// from https://central.sonatype.com/ afterward), or `nmcpPublishAggregationToCentralPortalSnapshots`
// for a `-SNAPSHOT` version. The release upload also runs from .github/workflows/publish.yml.
plugins {
  id("com.gradleup.nmcp.settings") version "1.6.2"
}
val centralSecrets = Properties().apply {
  val secretsFile = file("secrets.properties")
  if (secretsFile.isFile) secretsFile.inputStream().use { load(it) }
}
nmcpSettings {
  centralPortal {
    username = providers.environmentVariable("CENTRAL_USERNAME").orNull
      ?: centralSecrets.getProperty("centralUsername")
    password = providers.environmentVariable("CENTRAL_PASSWORD").orNull
      ?: centralSecrets.getProperty("centralPassword")
    publishingType = "USER_MANAGED"
  }
}

include("obfaryn-api")
include("obfaryn-core")
include("obfaryn-cli")
include("obfaryn-gradle-plugin")
include("obfaryn-annotations")
include("obfaryn-runtime")
include("obfaryn-transformer")
include("obfaryn-platform-kit")

// external platforms
include("platforms:paper")
include("platforms:springboot")

include("obfaryn-standard")
include("obfaryn-benchmarks")
include("examples:custom-extension")

include("platforms:mc-mod")

// Platform compatibility tests: fixture plugins/mods obfuscated via the in-tree
// obfaryn-gradle-plugin and exercised against a platform's own test harness (not published
// artifacts), one subproject per platform so dependency sets never mix.
include("platform-tests:paper-test")
include("platform-tests:mc-mod-test")

include("obfaryn-bytecode")