plugins {
  java
  kotlin("jvm")
  application
}

repositories {
  mavenCentral()
}

dependencies {
  implementation(project(":obfaryn-standard"))
  implementation(libs.picocli)
  // `abi-diff` reads the public surface of two output JARs directly; ASM is implementation-scoped
  // in core/standard, so the CLI needs its own dependency to parse class files.
  implementation(libs.asm)
  testImplementation(project(":examples:custom-extension"))
  testImplementation(platform(libs.junit5.bom))
  testImplementation(libs.junit.jupiter)
  testRuntimeOnly(libs.junit.platform.launcher)
}

application {
  mainClass.set("com.peco2282.obfaryn.cli.MainKt")
  applicationName = "obfaryn"
}

tasks.named<Tar>("distTar") {
  compression = Compression.GZIP
  archiveExtension.set("tar.gz")
}

tasks.jar {
  manifest.attributes["Main-Class"] = "com.peco2282.obfaryn.cli.MainKt"
  // Surfaced by `obfaryn --version`; read from the sealed jar's manifest at runtime.
  manifest.attributes["Implementation-Version"] = project.version.toString()
}

tasks.test {
  useJUnitPlatform()
}
