package com.peco2282.obfaryn.core

/**
 * Warns when a renamed application class's **original** name survives verbatim in a retained text
 * resource.
 *
 * Resources are never class-name-rewritten and never string-encrypted, so a configuration or
 * descriptor that names an application class by string -- a `plugin.yml`/`bukkit.yml` `main:`, a
 * Spring bean `class=`, a logging-config appender, a DI descriptor, or a hand-maintained registry
 * that a `kotlin-reflect` lookup resolves by the class's original declared name -- still spells the
 * original name after that class is renamed, so the reference dangles at runtime. The existing keep
 * machinery only covers `META-INF/services`, the JAR manifest entrypoints and literal
 * `Class.forName`/`MethodHandles.Lookup` bytecode (see [ReflectionScanner]); a generic config file is
 * one of the boundaries docs/semantic-validation.md calls out as still requiring an explicit keep
 * rule. This turns that silent, documented boundary into an actionable diagnostic.
 *
 * It is **warn-only**: the fix is a keep rule or a resource exclusion, a choice only the build author
 * can make (the surviving name may be intentional, or a false positive in prose), so this never keeps
 * or rewrites anything on its own. It is scoped to **application** classes that were **actually
 * renamed** and matches the exact dotted fully-qualified name on identifier boundaries, so a kept
 * class, an unrenamed dependency or a longer name that merely ends with the same text does not fire.
 */
object ResourceReferenceScanner {

  // Resources the engine rewrites or already accounts for, so an original name appearing there is
  // not an un-handled dangling reference: compiled classes, Kotlin module descriptors (rewritten by
  // the metadata remapper), service files (their classes are kept, hence never in the renamed set),
  // the manifest and stripped JAR signatures.
  private val SIGNATURE = Regex("(?i)^META-INF/[^/]+\\.(SF|RSA|DSA|EC)$")

  private fun handled(path: String) =
    path.endsWith(".class") || path.endsWith(".kotlin_module") || path == "META-INF/MANIFEST.MF" ||
      path.startsWith("META-INF/services/") || SIGNATURE.matches(path)

  /**
   * @param resources the retained (non-excluded) resource entries, by path, as raw bytes.
   * @param renamedApplicationClasses original internal name -> new internal name, for application
   *   classes whose name changed.
   * @return one warning per resource that names a renamed application class by its original name.
   */
  fun scan(resources: Map<String, ByteArray>, renamedApplicationClasses: Map<String, String>): List<String> {
    if (renamedApplicationClasses.isEmpty()) return emptyList()
    val patterns = renamedApplicationClasses.entries
      .map { (original, renamed) ->
        val dotted = original.replace('/', '.')
        // Match the dotted FQN on identifier boundaries: not preceded by an identifier char or a dot
        // (which would make it the tail of a longer, different FQN) and not followed by an identifier
        // char (so `com.app.Foo` does not match `com.app.FooBar`; a trailing dot, an inner-class
        // reference, is allowed).
        Triple(Regex("(?<![\\w.$])" + Regex.escape(dotted) + "(?![\\w$])"), dotted, renamed.replace('/', '.'))
      }
    val warnings = mutableListOf<String>()
    for ((path, bytes) in resources.toSortedMap()) {
      if (handled(path) || bytes.isEmpty() || bytes.contains(0)) continue  // 0 byte => treat as binary
      val text = bytes.toString(Charsets.UTF_8)
      val hits = patterns.filter { it.first.containsMatchIn(text) }
      if (hits.isEmpty()) continue
      val named = hits.map { "${it.second} -> ${it.third}" }.sorted()
      warnings += "Resource $path names renamed application class(es) $named by their original name; " +
        "resources are not rewritten, so add a keep rule (or exclude the resource) if the name is " +
        "resolved by configuration or reflection (e.g. kotlin-reflect by original name)."
    }
    return warnings
  }
}
