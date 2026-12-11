/*
 * Platform-kit · ASM utility shim (deprecated).
 *
 * `ASMUtils` moved to `obfaryn-bytecode`; this alias keeps the old
 * `com.peco2282.obfaryn.platformkit.ASMUtils` name compiling for existing Kotlin callers.
 */
package com.peco2282.obfaryn.platformkit

/** @see com.peco2282.obfaryn.bytecode.ASMUtils */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.ASMUtils"))
typealias ASMUtils = com.peco2282.obfaryn.bytecode.ASMUtils
