/*
 * Platform-kit · supertype tests.
 *
 * The standard-free core (`Map`/`Class`-based `isSubtypeOf`) now lives in `obfaryn-bytecode`; the
 * declarations here are thin, deprecated forwarders kept for source compatibility. The context-aware
 * overloads that resolve a run's `classes` map (`PlatformContext`/`ObfuscationContext`) stay here,
 * since they depend on `obfaryn-api`, and delegate straight to the bytecode core. See
 * `PlatformConfigurationExtensions.kt` for the end-to-end provider flow.
 */
package com.peco2282.obfaryn.platformkit

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.PlatformContext
import com.peco2282.obfaryn.bytecode.isSubtypeOf as bcIsSubtypeOf
import org.objectweb.asm.tree.ClassNode

/** @see com.peco2282.obfaryn.bytecode.isSubtypeOf */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isSubtypeOf(name, supertypeName)"))
fun Map<String, ClassNode>.isSubtypeOf(name: String, supertypeName: String): Boolean = bcIsSubtypeOf(name, supertypeName)

/** @see com.peco2282.obfaryn.bytecode.isSubtypeOf */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isSubtypeOf(name, supertype)"))
fun Map<String, ClassNode>.isSubtypeOf(name: String, supertype: Class<*>): Boolean = bcIsSubtypeOf(name, supertype)

/** @see com.peco2282.obfaryn.bytecode.isSubtypeOf */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isSubtypeOf<T>(name)"))
inline fun <reified T> Map<String, ClassNode>.isSubtypeOf(name: String): Boolean = bcIsSubtypeOf<T>(name)

/**
 * True if [name] is or extends/implements [supertypeName] within this run's loaded classes. Both
 * names may use dotted or JVM internal form; a class outside the run ends that branch of the walk,
 * so a hierarchy that crosses the application boundary may under-report.
 */
fun PlatformContext.isSubtypeOf(name: String, supertypeName: String): Boolean = classes.bcIsSubtypeOf(name, supertypeName)

/** @see PlatformContext.isSubtypeOf */
fun ObfuscationContext.isSubtypeOf(name: String, supertypeName: String): Boolean = classes.bcIsSubtypeOf(name, supertypeName)

/**
 * True if [name] is or extends/implements [supertype], computed from the real class. Only usable
 * when [supertype] is on the current classpath; a framework type deliberately not depended on still
 * needs the string-based overload above.
 */
fun PlatformContext.isSubtypeOf(name: String, supertype: Class<*>): Boolean = classes.bcIsSubtypeOf(name, supertype)

/** @see PlatformContext.isSubtypeOf */
fun ObfuscationContext.isSubtypeOf(name: String, supertype: Class<*>): Boolean = classes.bcIsSubtypeOf(name, supertype)

/** `context.isSubtypeOf<Runnable>(name)`; see the [Class]-based overload above. */
inline fun <reified T> PlatformContext.isSubtypeOf(name: String): Boolean = classes.bcIsSubtypeOf<T>(name)

/** @see PlatformContext.isSubtypeOf */
inline fun <reified T> ObfuscationContext.isSubtypeOf(name: String): Boolean = classes.bcIsSubtypeOf<T>(name)
