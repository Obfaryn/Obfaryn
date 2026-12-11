/*
 * Platform-kit · instruction-builder shims (deprecated).
 *
 * The instruction builder and its DSL moved to `obfaryn-bytecode`. The aliases and forwarders here
 * keep the old `com.peco2282.obfaryn.platformkit.asm` names compiling for existing Kotlin callers;
 * new code should import `com.peco2282.obfaryn.bytecode.asm` directly.
 */
package com.peco2282.obfaryn.platformkit.asm

import com.peco2282.obfaryn.bytecode.asm.buildMethod as bcBuildMethod
import com.peco2282.obfaryn.bytecode.asm.ifElse as bcIfElse
import com.peco2282.obfaryn.bytecode.asm.ifThen as bcIfThen
import com.peco2282.obfaryn.bytecode.asm.on as bcOn
import com.peco2282.obfaryn.bytecode.asm.otherwise as bcOtherwise
import com.peco2282.obfaryn.bytecode.asm.tryCatch as bcTryCatch
import com.peco2282.obfaryn.bytecode.asm.whileLoop as bcWhileLoop

/** @see com.peco2282.obfaryn.bytecode.asm.InstructionBuilder */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.InstructionBuilder"))
typealias InstructionBuilder = com.peco2282.obfaryn.bytecode.asm.InstructionBuilder

/** @see com.peco2282.obfaryn.bytecode.asm.BuiltMethod */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.BuiltMethod"))
typealias BuiltMethod = com.peco2282.obfaryn.bytecode.asm.BuiltMethod

/** @see com.peco2282.obfaryn.bytecode.asm.SwitchBuilder */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.SwitchBuilder"))
typealias SwitchBuilder = com.peco2282.obfaryn.bytecode.asm.SwitchBuilder

/** @see com.peco2282.obfaryn.bytecode.asm.buildMethod */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.buildMethod(block)"))
inline fun buildMethod(
  block: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
): com.peco2282.obfaryn.bytecode.asm.BuiltMethod = bcBuildMethod(block)

/** @see com.peco2282.obfaryn.bytecode.asm.on */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.on(key, body)"))
fun com.peco2282.obfaryn.bytecode.asm.SwitchBuilder.on(
  key: Int,
  body: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
): com.peco2282.obfaryn.bytecode.asm.SwitchBuilder = bcOn(key, body)

/** @see com.peco2282.obfaryn.bytecode.asm.otherwise */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.otherwise(body)"))
fun com.peco2282.obfaryn.bytecode.asm.SwitchBuilder.otherwise(
  body: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
): com.peco2282.obfaryn.bytecode.asm.SwitchBuilder = bcOtherwise(body)

/** @see com.peco2282.obfaryn.bytecode.asm.tryCatch */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.tryCatch(exceptionType, body, handler)"))
fun com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.tryCatch(
  exceptionType: String?,
  body: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
  handler: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
): com.peco2282.obfaryn.bytecode.asm.InstructionBuilder = bcTryCatch(exceptionType, body, handler)

/** @see com.peco2282.obfaryn.bytecode.asm.ifThen */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.ifThen(skipOpcode, thenBody)"))
fun com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.ifThen(
  skipOpcode: Int,
  thenBody: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
): com.peco2282.obfaryn.bytecode.asm.InstructionBuilder = bcIfThen(skipOpcode, thenBody)

/** @see com.peco2282.obfaryn.bytecode.asm.ifElse */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.ifElse(skipOpcode, thenBody, elseBody)"))
fun com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.ifElse(
  skipOpcode: Int,
  thenBody: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
  elseBody: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
): com.peco2282.obfaryn.bytecode.asm.InstructionBuilder = bcIfElse(skipOpcode, thenBody, elseBody)

/** @see com.peco2282.obfaryn.bytecode.asm.whileLoop */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.asm.whileLoop(backOpcode, condition, body)"))
fun com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.whileLoop(
  backOpcode: Int,
  condition: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
  body: com.peco2282.obfaryn.bytecode.asm.InstructionBuilder.() -> Unit,
): com.peco2282.obfaryn.bytecode.asm.InstructionBuilder = bcWhileLoop(backOpcode, condition, body)
