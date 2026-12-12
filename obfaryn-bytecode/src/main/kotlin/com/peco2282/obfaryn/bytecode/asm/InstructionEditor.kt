package com.peco2282.obfaryn.bytecode.asm

import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.MethodNode

/**
 * In-place edits to an existing [MethodNode]'s instruction list, with the two idioms the engine
 * repeats everywhere: take a stable [snapshot] to iterate while editing, and [replace] a matched
 * instruction (or [prepend] / [remove] one) with a new sequence.
 *
 * Why a snapshot: editing `method.instructions` while iterating it live would visit the instructions
 * just inserted (and re-process them) or skip past removed ones. [snapshot] copies the current nodes
 * into a list, so a loop that replaces or removes as it goes sees each original instruction exactly
 * once — the universal `for (insn in method.instructions.toArray()) { … }` pattern, named.
 *
 * Why go through here for a [BuiltMethod]: ASM keeps a `tryCatch` body's handler table on the
 * [MethodNode], not in the [InsnList]. Splicing `built.instructions()` in by hand drops that table;
 * [replace] (and [BuiltMethod.insertBefore]) move the handlers along with the instructions, once.
 *
 * This is a mechanical editor: it does not recompute frames or `maxStack`/`maxLocals`. A caller that
 * changes stack or local usage updates those (or requests frame recomputation) as it does today.
 */
object InstructionEditor {
  /** The method's instructions as a stable list, safe to iterate while [method] is being edited. */
  @JvmStatic
  fun snapshot(method: MethodNode): List<AbstractInsnNode> = method.instructions.toArray().asList()

  /** Replaces [target] with [replacement] (moved in before [target], then [target] removed). */
  @JvmStatic
  fun replace(method: MethodNode, target: AbstractInsnNode, replacement: InsnList) {
    method.instructions.insertBefore(target, replacement)
    method.instructions.remove(target)
  }

  /** Replaces the single node [target] with the single node [replacement]. */
  @JvmStatic
  fun replace(method: MethodNode, target: AbstractInsnNode, replacement: AbstractInsnNode) {
    method.instructions.set(target, replacement)
  }

  /**
   * Replaces [target] with a built body, carrying its `tryCatch` handler table onto [method]. The
   * [BuiltMethod] is consumed (applies once), like [BuiltMethod.applyTo].
   */
  @JvmStatic
  fun replace(method: MethodNode, target: AbstractInsnNode, replacement: BuiltMethod) {
    replacement.insertBefore(method, target)
    method.instructions.remove(target)
  }

  /** Inserts [instructions] at the start of [method]'s body (before its first instruction). */
  @JvmStatic
  fun prepend(method: MethodNode, instructions: InsnList) {
    method.instructions.insert(instructions)
  }

  /** Removes [target] from [method]'s body. */
  @JvmStatic
  fun remove(method: MethodNode, target: AbstractInsnNode) {
    method.instructions.remove(target)
  }
}
