package com.peco2282.obfaryn.annotations

/**
 * Marks an annotation declaration as an Obfaryn *bundle*: a user-defined composite that stands in
 * for the set of Obfaryn (or extension) policy annotations placed on the same declaration.
 *
 * Works like [kotlin.DslMarker] or `kotlin.RequiresOptIn` in spirit — it is a meta-marker, opted in
 * explicitly, so Obfaryn only expands annotations that carry it and never crawls arbitrary
 * annotations. Apply it to an `annotation class` that also carries the policy annotations to bundle:
 *
 * ```kotlin
 * @ObfuscationBundle
 * @Protection(ProtectionLevel.STRONG)
 * @HotPath
 * annotation class SecureHot
 *
 * @SecureHot fun compute() { ... } // resolved as if @Protection(STRONG) @HotPath were written here
 * ```
 *
 * Before policy resolution Obfaryn copies the bundle declaration's own policy annotations onto every
 * class, method or field that uses the bundle, so the existing annotation-driven selection (Obfaryn's
 * built-in passes and host-loaded extension recipes alike) picks them up unchanged. A bundle may
 * itself carry another bundle; expansion recurses with a cycle guard. An annotation written directly
 * on a declaration takes precedence over the same annotation contributed by a bundle. The bundle only
 * composes annotations that already have meaning to some pass; it does not create new transformation
 * behavior.
 *
 * The bundle declaration must be reachable when obfuscating — in the input itself or on the
 * configured classpath — and retained in bytecode (`BINARY` or `RUNTIME`; a `SOURCE`-retained
 * annotation is not present to read). A declaration that cannot be found is left unexpanded.
 */
@Target(AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class ObfuscationBundle
