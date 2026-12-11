package com.peco2282.obfaryn.bytecode.asm;

import java.util.Collections;
import java.util.List;

import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/**
 * The result of {@link InstructionBuilder#build()} / {@link InstructionBuilder#buildCopy()}: a
 * method body's instruction list together with the handler table its {@code tryCatch} calls
 * produced. The two travel together because ASM keeps handler blocks on the {@link MethodNode}
 * rather than in the {@link InsnList}, and their labels must stay the same instances.
 *
 * <p>Apply both at once with {@link #applyTo(MethodNode)} so the handler table is never left behind.
 */
public final class BuiltMethod {

	private final InsnList instructions;
	private final List<TryCatchBlockNode> tryCatchBlocks;
	private boolean applied;

	BuiltMethod(InsnList instructions, List<TryCatchBlockNode> tryCatchBlocks) {
		this.instructions = instructions;
		this.tryCatchBlocks = Collections.unmodifiableList(tryCatchBlocks);
	}

	/** The assembled instruction list. */
	public InsnList instructions() {
		return instructions;
	}

	/** The handler table to place on the method; empty when no {@code tryCatch} was used. */
	public List<TryCatchBlockNode> tryCatchBlocks() {
		return tryCatchBlocks;
	}

	/**
	 * Adds the instructions and the handler table to {@code methodNode}. The instructions are
	 * <em>moved</em> into the method (the list ends up empty), as with
	 * {@code methodNode.instructions.add(...)}.
	 *
	 * <p>A {@code BuiltMethod} applies <em>once</em>: because the instructions are moved out, a second
	 * call would add no instructions yet re-add the handler table, leaving dangling exception handlers.
	 * Calling {@code applyTo} again therefore throws {@link IllegalStateException}; build another body
	 * with {@link InstructionBuilder#build()} (or {@link InstructionBuilder#buildCopy()} to keep the
	 * builder reusable) for each target method.
	 *
	 * @throws IllegalStateException if this {@code BuiltMethod} has already been applied.
	 */
	public void applyTo(MethodNode methodNode) {
		if (applied) {
			throw new IllegalStateException(
				"BuiltMethod.applyTo has already been called: its instructions were moved into a method, "
					+ "so applying it again would re-add only the exception handlers. Build a fresh body for "
					+ "each target method.");
		}
		applied = true;
		methodNode.instructions.add(instructions);
		methodNode.tryCatchBlocks.addAll(tryCatchBlocks);
	}
}
