package com.peco2282.obfaryn.api.transformer

/**
 * Optional capability for a [Transformer] that removes high-value constants from `@HotPath` code.
 *
 * `@HotPath` suppresses every runtime body pass, so by default such constants ship in plaintext and
 * the host's HotPath-leak diagnostic warns about them. A pass that hardens them (for example by
 * hoisting each into a `private static final` field whose class initializer reconstructs the value,
 * leaving the hot site a single field read) implements this interface to declare which classes it
 * fully covered this run. The host then omits the leak warning for those classes, so the diagnostic
 * reflects what actually ships rather than the pre-transform source.
 *
 * Report an owner only when EVERY high-value constant the diagnostic would flag in it was hardened:
 * a class left partly in plaintext (for example because the backing cipher for one constant kind was
 * not enabled) must still warn. The host reads this once, after the pipeline has run, so populate it
 * during [Transformer.transform]; names are the original internal names (e.g. `com/acme/Foo`), as the
 * diagnostic also uses them, so a pass that runs before renaming reports them as it saw them.
 *
 * This is a diagnostic-suppression hook only. Implementing it makes no claim about protection
 * strength and the host reads it solely to keep the warning honest; it never changes transformation.
 *
 * @since 1.16.1
 */
interface HotPathConstantHardener {
  /**
   * Internal names of classes whose `@HotPath` high-value constants this pass fully hardened this
   * run. Empty when the pass hardened nothing (for example when it is disabled).
   */
  val hardenedHotPathOwners: Set<String>
}
