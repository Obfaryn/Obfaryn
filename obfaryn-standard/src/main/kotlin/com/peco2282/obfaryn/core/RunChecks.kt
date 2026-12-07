package com.peco2282.obfaryn.core

/** Configuration checks and diagnostics that the single-artifact and the assembly paths must report identically. */
object RunChecks {
  private val identifier = Regex("[A-Za-z_$][A-Za-z0-9_$]*(/[A-Za-z_$][A-Za-z0-9_$]*)*")
  private val signature = Regex("(?i)^META-INF/[^/]+\\.(SF|RSA|DSA|EC)$")

  fun requireValidPackageFlattening(config: ObfuscationConfig) {
    require(
      !config.flattenPackages || (config.targetPackage != null && config.renameClasses &&
          identifier.matches(config.targetPackage.replace('.', '/')))
    ) {
      "flattenPackages requires a valid targetPackage and renameClasses = true"
    }
    require(config.targetPackage == null || config.flattenPackages) {
      "targetPackage is only used with flattenPackages = true"
    }
  }

  /** The STRIP-metadata and invalid-signature warnings for one archive. */
  fun metadataAndSignatureWarnings(stripAllMetadata: Boolean, metadataClasses: Int, resourcePaths: Collection<String>): List<String> {
    val warnings = mutableListOf<String>()
    if (stripAllMetadata && metadataClasses > 0) {
      warnings += "STRIP kotlin.Metadata on $metadataClasses classes may break Kotlin reflection and metadata-dependent libraries such as kotlinx.serialization"
    }
    val signatures = resourcePaths.filter { signature.matches(it) }
    if (signatures.isNotEmpty()) warnings += "Removed invalid JAR signatures: ${signatures.joinToString()}"
    return warnings
  }
}
