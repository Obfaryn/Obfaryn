package com.peco2282.obfaryn.platformkit;

import com.peco2282.obfaryn.platformkit.asm.InstructionBuilder;

/**
 * Java-friendly entry point to {@code obfaryn-platform-kit}'s ASM helpers. It currently exposes a
 * single factory for the bytecode-assembly builder, so Java callers need not import the builder's
 * package to start one.
 *
 * <p>This interface is not instantiable; its member is {@code static}.
 *
 * @see InstructionBuilder
 */
public interface ASMUtils {

	/**
	 * Creates a fresh {@link InstructionBuilder} for assembling one method body's instruction list.
	 * Equivalent to {@link InstructionBuilder#create()}.
	 *
	 * @return a new, empty instruction builder
	 */
	static InstructionBuilder newInstruction() {
		return InstructionBuilder.create();
	}
}
