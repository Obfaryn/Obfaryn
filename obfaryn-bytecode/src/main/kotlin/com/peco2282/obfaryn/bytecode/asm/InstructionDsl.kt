package com.peco2282.obfaryn.bytecode.asm

import java.util.function.Consumer

/**
 * Kotlin `receiver`-lambda sugar over [com.peco2282.obfaryn.bytecode.asm.InstructionBuilder]. These wrappers add no behaviour of their
 * own; every instruction method lives on the one builder, shared by Java (fluent chain) and Kotlin
 * (receiver DSL), so there is a single place to maintain.
 */

/**
 * Builds a [com.peco2282.obfaryn.bytecode.asm.BuiltMethod] from a receiver-lambda block. Equivalent to `create().apply(block).build()`.
 * Apply it with [com.peco2282.obfaryn.bytecode.asm.BuiltMethod.applyTo], or take [com.peco2282.obfaryn.bytecode.asm.BuiltMethod.instructions] when no `tryCatch` is used.
 */
inline fun buildMethod(block: InstructionBuilder.() -> Unit): BuiltMethod =
	InstructionBuilder.create().apply(block).build()

/**
 * Receiver-lambda form of [com.peco2282.obfaryn.bytecode.asm.SwitchBuilder.on]. Inside the config lambda of
 * [InstructionBuilder.lookupSwitch] / [InstructionBuilder.tableSwitch] the collector is the `it`
 * parameter, so a case reads `it.on(1) { ldc("one"); insn(ARETURN) }`.
 */
fun SwitchBuilder.on(key: Int, body: InstructionBuilder.() -> Unit): SwitchBuilder = on(key) { it.body() }

/** Receiver-lambda form of [SwitchBuilder.otherwise]. */
fun SwitchBuilder.otherwise(body: InstructionBuilder.() -> Unit): SwitchBuilder = otherwise { it.body() }

/** Receiver-lambda form of [InstructionBuilder.tryCatch]. */
fun InstructionBuilder.tryCatch(
  exceptionType: String?,
  body: InstructionBuilder.() -> Unit,
  handler: InstructionBuilder.() -> Unit,
): InstructionBuilder = tryCatch({ it.body() }, exceptionType) { it.handler() }

/** Receiver-lambda form of [InstructionBuilder.ifThen]. */
fun InstructionBuilder.ifThen(skipOpcode: Int, thenBody: InstructionBuilder.() -> Unit): InstructionBuilder = ifThen(skipOpcode, Consumer { it.thenBody() })

/** Receiver-lambda form of [InstructionBuilder.ifElse]. */
fun InstructionBuilder.ifElse(
  skipOpcode: Int,
  thenBody: InstructionBuilder.() -> Unit,
  elseBody: InstructionBuilder.() -> Unit,
): InstructionBuilder = ifElse(skipOpcode, { it.thenBody() }) { it.elseBody() }

/** Receiver-lambda form of [InstructionBuilder.whileLoop]. */
fun InstructionBuilder.whileLoop(
  backOpcode: Int,
  condition: InstructionBuilder.() -> Unit,
  body: InstructionBuilder.() -> Unit,
): InstructionBuilder = whileLoop({ it.condition() }, backOpcode) { it.body() }
