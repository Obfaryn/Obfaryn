package com.peco2282.obfaryn.platformkit.asm;

import java.util.function.Consumer;

/**
 * Collects the cases of a {@link InstructionBuilder#lookupSwitch} or
 * {@link InstructionBuilder#tableSwitch}. Each case body is a {@link Consumer} that receives the
 * parent {@link InstructionBuilder}; the enclosing switch call lays the bodies out after the switch
 * instruction and manages their labels, the trailing break jumps and the {@code default} wiring.
 */
public interface SwitchBuilder {

	/**
	 * Registers the body for integer key {@code key}. For a {@code tableSwitch}, {@code key} must lie
	 * within the declared {@code [min, max]} range. A key may be registered at most once.
	 */
	SwitchBuilder on(int key, Consumer<InstructionBuilder> body);

	/**
	 * Registers the {@code default} case body. Optional; when omitted the default label falls through
	 * to the end of the switch. May be set at most once.
	 */
	SwitchBuilder otherwise(Consumer<InstructionBuilder> body);
}
