/*
 * Platform authoring · supertype tests.
 *
 * The standard-free core (`Map`/`Class`-based `isSubtypeOf`) lives in `obfaryn-bytecode`. The
 * context-aware overloads here resolve a run's `classes` map (`PlatformContext`/`ObfuscationContext`)
 * and delegate straight to the bytecode core. See `PlatformConfigurationExtensions.kt` for the
 * end-to-end provider flow.
 */
package com.peco2282.obfaryn.api.platform

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.PlatformContext
import com.peco2282.obfaryn.bytecode.isSubtypeOf


/**
 * True if [name] is or extends/implements [supertypeName] within this run's loaded classes. Both
 * names may use dotted or JVM internal form; a class outside the run ends that branch of the walk,
 * so a hierarchy that crosses the application boundary may under-report.
 */
fun PlatformContext.isSubtypeOf(name: String, supertypeName: String): Boolean = classes.isSubtypeOf(name, supertypeName)

/** @see PlatformContext.isSubtypeOf */
fun ObfuscationContext.isSubtypeOf(name: String, supertypeName: String): Boolean = classes.isSubtypeOf(name, supertypeName)

/**
 * True if [name] is or extends/implements [supertype], computed from the real class. Only usable
 * when [supertype] is on the current classpath; a framework type deliberately not depended on still
 * needs the string-based overload above.
 */
fun PlatformContext.isSubtypeOf(name: String, supertype: Class<*>): Boolean = classes.isSubtypeOf(name, supertype)

/** @see PlatformContext.isSubtypeOf */
fun ObfuscationContext.isSubtypeOf(name: String, supertype: Class<*>): Boolean = classes.isSubtypeOf(name, supertype)

/** `context.isSubtypeOf<Runnable>(name)`; see the [Class]-based overload above. */
inline fun <reified T> PlatformContext.isSubtypeOf(name: String): Boolean = classes.isSubtypeOf<T>(name)

/** @see PlatformContext.isSubtypeOf */
inline fun <reified T> ObfuscationContext.isSubtypeOf(name: String): Boolean = classes.isSubtypeOf<T>(name)
