package com.peco2282.obfaryn.core.jar

/** Returns every parent directory needed to expose [entryNames] through class-loader resources. */
fun jarDirectoryNames(entryNames: Iterable<String>): List<String> = buildSet {
  for (name in entryNames) {
    var separator = name.indexOf('/')
    while (separator >= 0) {
      add(name.substring(0, separator + 1))
      separator = name.indexOf('/', separator + 1)
    }
  }
}.sorted()

private const val MANIFEST_PATH = "META-INF/MANIFEST.MF"

/**
 * [entries] in their given order, except that the manifest and its directory lead.
 *
 * `JarInputStream` only recognizes a manifest found there, so a streaming reader of an archive in any other
 * order sees no `Main-Class` or other attributes.
 */
fun <T> manifestFirst(entries: List<T>, name: (T) -> String): List<T> {
  if (entries.none { name(it) == MANIFEST_PATH }) return entries
  return entries.sortedBy { when (name(it)) { "META-INF/" -> 0; MANIFEST_PATH -> 1; else -> 2 } }
}
