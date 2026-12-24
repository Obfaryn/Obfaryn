package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.context.ResourceEntry
import org.objectweb.asm.ClassReader

/**
 * Multi-Release JAR safety check shared by the single-artifact and the cross-artifact assembly paths.
 *
 * Versioned classes (class files under `META-INF/versions/`) are preserved byte-for-byte, so one that could
 * refer to a renamed application class would break at run time without any build-time signal. The run
 * is therefore refused unless every versioned class provably stays clear of the application roots.
 */
object MultiReleaseGuard {
  private val versioned = Regex("META-INF/versions/[0-9]+/.+\\.class")

  /** Returns the warnings to report, or throws [IllegalArgumentException] when the archive is unsafe to transform. */
  fun check(resources: Map<String, ResourceEntry>, applicationRoots: List<String>, stripAllMetadata: Boolean): List<String> {
    val classes = resources.filterKeys { versioned.matches(it) }
    if (classes.isEmpty()) return emptyList()
    require(applicationRoots.isNotEmpty() && !stripAllMetadata) {
      "Multi-Release JAR requires an application package root and AUTO/PRESERVE Kotlin Metadata mode"
    }
    for ((path, resource) in classes) {
      val name = ClassReader(resource.data).className
      val raw = resource.data.toString(Charsets.ISO_8859_1)
      // Check both the internal form (`com/app/`, descriptors and references) and the dotted form
      // (`com.app.`), which is how a `Class.forName("com.app.X")` string literal is stored in the
      // constant pool; a slash-only scan misses that and would pass an unsafe versioned class.
      require(applicationRoots.none {
        val dotted = it.replace('/', '.')
        name.startsWith("$it/") || raw.contains("$it/") || raw.contains("$dotted.")
      }) {
        "Versioned class $path may refer to renamed application classes; refusing unsafe transformation"
      }
    }
    return listOf("Preserved ${classes.size} Multi-Release class entries without modification")
  }
}
