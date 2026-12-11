/*
 * Bytecode · method naming helpers.
 *
 * Standard-free helpers for choosing names of methods generated into a class. No dependency on any
 * other Obfaryn module: a `ClassNode` and the prefix are all that is needed.
 */
package com.peco2282.obfaryn.bytecode

import org.objectweb.asm.tree.ClassNode

/**
 * Finds an unused method name for this class, conservatively avoiding every existing overload.
 *
 * The result equals [prefix] when no method of that name exists; otherwise a `$`-suffixed variant
 * (`prefix$1`, `prefix$2`, …) that collides with no existing method name. Because it ignores
 * descriptors, the chosen name is free of *every* overload of a same-named method, which is what a
 * generated helper or accessor needs.
 *
 * @throws IllegalArgumentException if [prefix] is blank or contains a character illegal in a JVM
 *   method name (`.`, `;`, `/`, `[`, `<`, `>`).
 */
fun ClassNode.uniqueMethodName(prefix: String): String {
  require(prefix.isNotBlank() && prefix.none { it in ".;/[<>" }) { "Invalid method name prefix: $prefix" }
  val names = methods.mapTo(hashSetOf()) { it.name }
  var candidate = prefix
  var suffix = 0
  while (candidate in names) candidate = "$prefix$${++suffix}"
  return candidate
}
