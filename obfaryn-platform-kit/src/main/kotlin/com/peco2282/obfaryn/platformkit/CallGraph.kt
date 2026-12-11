/*
 * Platform-kit · reachability.
 *
 * `methodCallClosure` expands a set of seed methods to everything they transitively call within a
 * scope. A provider that has identified entry or hot methods (by name, annotation or supertype) uses
 * it to carry that classification to their helpers — e.g. so the callees of an event handler or tick
 * callback are excluded from virtualization alongside it. See `PlatformConfigurationExtensions.kt`
 * for the end-to-end provider flow.
 */
package com.peco2282.obfaryn.platformkit

import com.peco2282.obfaryn.api.PlatformContext
import com.peco2282.obfaryn.api.transformer.MemberKey
import com.peco2282.obfaryn.bytecode.MethodRef
import com.peco2282.obfaryn.bytecode.methodCallClosure as bcMethodCallClosure
import org.objectweb.asm.tree.ClassNode

/**
 * [seeds] plus every method reachable from them by following `invoke*` instructions, restricted
 * to methods on a class accepted by [scope]. Calls to constructors and static initializers
 * (`<init>`/`<clinit>`) are not followed, so those bodies are reached only when given directly as a
 * seed; this matches how callers usually care about reachable *behavior*, not initialization. A
 * seed outside [scope] or missing from this context is dropped silently rather than failing the call.
 *
 * Typical use: start from methods identified as performance-sensitive by name/annotation, then
 * propagate that classification to whatever they call, so a hot callback's helpers are not
 * virtualized out from under it.
 *
 * The reachability walk itself is the standard-free [bcMethodCallClosure] in `obfaryn-bytecode`;
 * this wrapper adapts the host's [PlatformContext] classes and translates between [MemberKey] and
 * the module's [MethodRef] identity.
 */
fun PlatformContext.methodCallClosure(
  seeds: Set<MemberKey>,
  scope: (ClassNode) -> Boolean = { true },
): Set<MemberKey> =
  classes.bcMethodCallClosure(seeds.mapTo(hashSetOf()) { MethodRef(it.owner, it.name, it.desc) }, scope)
    .mapTo(linkedSetOf()) { MemberKey(it.owner, it.name, it.desc) }
