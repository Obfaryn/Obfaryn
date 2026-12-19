package com.peco2282.obfaryn.annotations

/**
 * Compile-time markers for code that cannot carry an annotation, such as a lambda body.
 *
 * A lambda expression cannot hold [NoVirtualize] (Kotlin expression annotations are source-only and
 * never reach bytecode). When follow-virtualization is enabled, Obfaryn pulls the synthetic bodies
 * of lambdas created inside a selected method into virtualization too; call [noVirtualize] as a
 * statement inside a specific lambda to keep that one lambda out, the per-lambda equivalent of
 * putting [NoVirtualize] on a method. It is a no-op at runtime and is stripped from the output when
 * follow-virtualization runs, so no reference to this class survives in the obfuscated artifact.
 */
object Obfaryn {
  /**
   * Opts the enclosing lambda out of follow-virtualization. No-op at runtime; removed from output.
   *
   * Only meaningful inside a lambda whose enclosing method is selected for virtualization and only
   * when follow-virtualization is enabled. Elsewhere it is an inert call that Obfaryn still strips.
   */
  @JvmStatic
  fun noVirtualize() {
  }
}
