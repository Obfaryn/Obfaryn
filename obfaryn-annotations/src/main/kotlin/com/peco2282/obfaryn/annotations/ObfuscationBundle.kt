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
 *
 * ## Stripping the composite from output
 *
 * By default a composite's own usage rides through to the shipped artifact: unlike Obfaryn's own
 * policy annotations (which are stripped by default), a user composite such as `@SecureHot` is an
 * ordinary user annotation and is left in place. Set [strip] to `true` to have Obfaryn remove, from
 * the output, everything this bundle contributed to each node that used it — the composite usage
 * itself and the annotations it expanded into — so the node carries no leftover map of which members
 * the author considered sensitive. Annotations the author wrote directly on a node (not supplied by
 * the bundle) are unaffected. Removal is descriptor-based and output-wide: a non-Obfaryn annotation
 * carried by a `strip = true` bundle is therefore removed wherever it appears in the output; protect
 * such a descriptor elsewhere with an explicit keep-annotations entry if you need it. The default,
 * `strip = false`, keeps the composite and matches the previous behavior.
 *
 * @property strip when `true`, remove this bundle's own usage and its contributed annotations from
 *   the output artifact after expansion and policy resolution have read them.
 */
@Target(AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class ObfuscationBundle(val strip: Boolean = false)
