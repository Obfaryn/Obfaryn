package com.peco2282.obfaryn.bytecode.asm;

import java.util.function.Consumer;

import com.peco2282.obfaryn.bytecode.DescriptorsKt;
import kotlin.jvm.JvmClassMappingKt;
import kotlin.reflect.KClass;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LabelNode;

/**
 * Fluent builder for a single method body's JVM instruction list ({@link InsnList}),
 * so that transformations and instruction injection can be written without juggling
 * raw opcodes. Offered as a public helper for external extension authors.
 *
 * <p>The builder has two layers. The <em>core layer</em> maps 1:1 to ASM instruction
 * nodes ({@link #insn}, {@link #varInsn}, {@link #methodInsn}, &hellip;); call order is
 * execution order. The <em>structured layer</em> ({@link #lookupSwitch}, {@link #tableSwitch},
 * {@link #tryCatch}, {@link #ifThen}, {@link #ifElse}, {@link #whileLoop}) wraps constructs
 * whose branches each own an instruction stream and hides their label bookkeeping. Sub-builders
 * write into the <em>same</em> {@link InsnList} and share the same label namespace as the parent.
 *
 * <p>Scope is one method body. Class definition, method signatures and stack-map frames are left
 * to {@code ClassWriter}/{@code MethodNode} ({@code COMPUTE_FRAMES}). The builder performs
 * <strong>no</strong> stack validation; the caller is responsible for keeping the operand stack
 * balanced. Mistakes surface later in ASM's verifier / frame computation.
 *
 * <p><strong>Not thread-safe.</strong> {@link InsnList} is an intrusive linked list; concurrent
 * use corrupts it. To assemble parts in parallel, give each thread its own builder and concatenate
 * the finished lists on a single thread.
 *
 * <p><strong>Moving semantics.</strong> Applying the result <em>moves</em> the nodes into the method
 * and empties the instruction list; it is not a copy. Use {@link #buildCopy()} for independent clones.
 *
 * <p>Typical use:
 * <pre>{@code
 * InstructionBuilder b = InstructionBuilder.create();
 * b.loadThis().fieldInsn(GETFIELD, owner, name, "I").pushInt(1).insn(IADD).insn(IRETURN)
 *  .build().applyTo(methodNode);
 * }</pre>
 * {@link BuiltMethod#applyTo(org.objectweb.asm.tree.MethodNode)} adds both the instructions and any
 * {@code tryCatch} handler table, so the handler registration is never forgotten.
 */
public interface InstructionBuilder {

	// --- ラベル（宣言 / 設置 / ジャンプ の3点セット）---

	/** Allocates a fresh, unplaced jump-target label. */
	LabelNode newLabel();

	/** Places {@code label} at the current position (equivalent to {@code visitLabel}). */
	InstructionBuilder mark(LabelNode label);

	/** Emits a conditional or unconditional jump ({@code GOTO}, {@code IFEQ}, {@code IF_ICMPLT}, &hellip;). */
	InstructionBuilder jump(int opcode, LabelNode label);

	// --- 素の命令 ---

	/** Operand-less instruction ({@code InsnNode}): {@code NOP}, {@code DUP}, {@code IADD}, {@code IRETURN}, &hellip; */
	InstructionBuilder insn(int opcode);

	/** Single-int-operand instruction ({@code IntInsnNode}): {@code BIPUSH}, {@code SIPUSH}, {@code NEWARRAY}. */
	InstructionBuilder intInsn(int opcode, int operand);

	/** Local-variable instruction ({@code VarInsnNode}): {@code ILOAD}/{@code ALOAD}/{@code ISTORE}/&hellip;/{@code RET}. */
	InstructionBuilder varInsn(int opcode, int index);

	/** Type instruction ({@code TypeInsnNode}): {@code NEW}, {@code ANEWARRAY}, {@code CHECKCAST}, {@code INSTANCEOF}. */
	InstructionBuilder typeInsn(int opcode, String internalName);

  default InstructionBuilder typeInsn(int opcode, Class<?> internal) {
    return typeInsn(opcode, DescriptorsKt.getInternalName(internal));
  }

  default InstructionBuilder typeInsn(int opcode, KClass<?> internal) {
    return typeInsn(opcode, DescriptorsKt.getInternalName(JvmClassMappingKt.getJavaClass(internal)));
  }

	/** Field access ({@code FieldInsnNode}): {@code GETSTATIC}/{@code PUTSTATIC}/{@code GETFIELD}/{@code PUTFIELD}. */
	InstructionBuilder fieldInsn(int opcode, String owner, String name, String desc);

  default InstructionBuilder fieldInsn(int opcode, Class<?> owner, String name, String desc) {
    return fieldInsn(opcode, DescriptorsKt.getInternalName(owner), name, desc);
  }

  default InstructionBuilder fieldInsn(int opcode, KClass<?> owner, String name, String desc) {
    return fieldInsn(opcode, DescriptorsKt.getInternalName(JvmClassMappingKt.getJavaClass(owner)), name, desc);
  }

	/** Method invocation ({@code MethodInsnNode}): {@code INVOKEVIRTUAL}/{@code SPECIAL}/{@code STATIC}/{@code INTERFACE}. */
	InstructionBuilder methodInsn(int opcode, String owner, String name, String desc, boolean itf);

	default InstructionBuilder methodInsn(int opcode, Class<?> owner, String name, String desc, boolean itf) {
    return methodInsn(opcode, DescriptorsKt.getInternalName(owner), name, desc, itf);
  }

	default InstructionBuilder methodInsn(int opcode, KClass<?> owner, String name, String desc, boolean itf) {
    return methodInsn(opcode, DescriptorsKt.getInternalName(JvmClassMappingKt.getJavaClass(owner)), name, desc, itf);
  }

	/**
	 * Constant load ({@code LdcInsnNode}). Accepted value types: {@link Integer}, {@link Float},
	 * {@link Long}, {@link Double}, {@link String}, {@code org.objectweb.asm.Type} (class literal /
	 * method type), {@code org.objectweb.asm.Handle} and {@code org.objectweb.asm.ConstantDynamic}.
	 * Prefer {@link #pushInt} over {@code ldc} for plain ints so small values use the compact forms.
	 */
	InstructionBuilder ldc(Object value);

	/** Local-variable increment ({@code IincInsnNode}): {@code IINC var, increment}. */
	InstructionBuilder iinc(int var, int increment);

	/** {@code INVOKEDYNAMIC} ({@code InvokeDynamicInsnNode}). */
	InstructionBuilder invokeDynamic(String name, String desc, Handle bootstrapMethod, Object... bootstrapArgs);

	/** {@code MULTIANEWARRAY} ({@code MultiANewArrayInsnNode}). */
	InstructionBuilder multiANewArray(String desc, int dimensions);

	// --- 便利系（default で opcode を隠蔽）---

	/** {@code ALOAD 0} — loads {@code this} on an instance method. */
	default InstructionBuilder loadThis() {
		return varInsn(Opcodes.ALOAD, 0);
	}

	/** Pushes an {@code int}, choosing {@code ICONST_*} / {@code BIPUSH} / {@code SIPUSH} / {@code LDC} by range. */
	default InstructionBuilder pushInt(int v) {
		if (v >= -1 && v <= 5) return insn(Opcodes.ICONST_0 + v);
		if (v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) return intInsn(Opcodes.BIPUSH, v);
		if (v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) return intInsn(Opcodes.SIPUSH, v);
		return ldc(Integer.valueOf(v));
	}

	/** Pushes a {@code long}, using {@code LCONST_0}/{@code LCONST_1} when possible. */
	default InstructionBuilder pushLong(long v) {
		if (v == 0L) return insn(Opcodes.LCONST_0);
		if (v == 1L) return insn(Opcodes.LCONST_1);
		return ldc(Long.valueOf(v));
	}

	/** Pushes a {@code float}, using {@code FCONST_0/1/2} when possible. */
	default InstructionBuilder pushFloat(float v) {
		// Bit-pattern compare so -0.0f is NOT emitted as FCONST_0 (which pushes +0.0f).
		if (Float.floatToRawIntBits(v) == 0) return insn(Opcodes.FCONST_0);
		if (v == 1.0f) return insn(Opcodes.FCONST_1);
		if (v == 2.0f) return insn(Opcodes.FCONST_2);
		return ldc(Float.valueOf(v));
	}

	/** Pushes a {@code double}, using {@code DCONST_0}/{@code DCONST_1} when possible. */
	default InstructionBuilder pushDouble(double v) {
		// Bit-pattern compare so -0.0 is NOT emitted as DCONST_0 (which pushes +0.0).
		if (Double.doubleToRawLongBits(v) == 0L) return insn(Opcodes.DCONST_0);
		if (v == 1.0d) return insn(Opcodes.DCONST_1);
		return ldc(Double.valueOf(v));
	}

	/** {@code INVOKESTATIC}. */
	default InstructionBuilder invokeStatic(String owner, String name, String desc) {
		return methodInsn(Opcodes.INVOKESTATIC, owner, name, desc, false);
	}

	/** {@code INVOKEVIRTUAL}. */
	default InstructionBuilder invokeVirtual(String owner, String name, String desc) {
		return methodInsn(Opcodes.INVOKEVIRTUAL, owner, name, desc, false);
	}

	/** {@code INVOKESPECIAL} (constructors, private and {@code super} calls). */
	default InstructionBuilder invokeSpecial(String owner, String name, String desc) {
		return methodInsn(Opcodes.INVOKESPECIAL, owner, name, desc, false);
	}
  default InstructionBuilder invokeSpecial(Class<?> owner, String name, String desc) {
    return methodInsn(Opcodes.INVOKESPECIAL, DescriptorsKt.getInternalName(owner), name, desc, false);
  }
  default InstructionBuilder invokeSpecial(KClass<?> owner, String name, String desc) {
    return methodInsn(Opcodes.INVOKESPECIAL, DescriptorsKt.getInternalName(JvmClassMappingKt.getJavaClass(owner)), name, desc, false);
  }

	/** {@code INVOKEINTERFACE} (the {@code itf} flag is set). */
	default InstructionBuilder invokeInterface(String owner, String name, String desc) {
		return methodInsn(Opcodes.INVOKEINTERFACE, owner, name, desc, true);
	}

	// --- 構造化層 ---

	/**
	 * Emits a {@code LOOKUPSWITCH} with one independent instruction stream per case. Keys may be
	 * given in any order and are sorted as the JVM requires. Each case body runs with its label set
	 * and a trailing {@code GOTO} to the shared end label (break-equivalent); the {@code default}
	 * case, if any, falls through to the end. All labels are managed internally.
	 */
	InstructionBuilder lookupSwitch(Consumer<SwitchBuilder> config);

	/**
	 * Emits a {@code TABLESWITCH} over the contiguous range {@code [min, max]}. Keys outside the
	 * range, or missing within it, go to the {@code default} case. Case bodies and labels behave as
	 * in {@link #lookupSwitch}.
	 */
	InstructionBuilder tableSwitch(int min, int max, Consumer<SwitchBuilder> config);

	/**
	 * Wraps a protected region and a single-type handler, building the start/end/handler labels and
	 * the {@link TryCatchBlockNode} internally. The protected body falls through past the handler on
	 * normal completion. The handler receives the thrown exception on the operand stack.
	 *
	 * <p>The {@code TryCatchBlockNode} is recorded on this builder and carried by the
	 * {@link BuiltMethod} that {@link #build()} returns (ASM keeps handler tables on the
	 * {@code MethodNode}, not in the {@link InsnList}); {@link BuiltMethod#applyTo} installs it.
	 *
	 * @param exceptionType internal name of the caught type, or {@code null} for a {@code finally}-style
	 *                      catch-all
	 */
	InstructionBuilder tryCatch(Consumer<InstructionBuilder> body, String exceptionType,
			Consumer<InstructionBuilder> handler);

	/**
	 * Runs {@code thenBody} unless the branch taken by {@code skipOpcode} fires. The caller pushes the
	 * comparison operands first; {@code skipOpcode} is the condition under which the body is
	 * <em>skipped</em> (e.g. {@code IFNE} to run the body only when the top of stack is {@code 0}).
	 */
	default InstructionBuilder ifThen(int skipOpcode, Consumer<InstructionBuilder> thenBody) {
		LabelNode end = newLabel();
		jump(skipOpcode, end);
		thenBody.accept(this);
		return mark(end);
	}

	/**
	 * Two-branch form of {@link #ifThen}: when {@code skipOpcode} fires, control transfers to
	 * {@code elseBody}; otherwise {@code thenBody} runs and jumps past the else branch.
	 */
	default InstructionBuilder ifElse(int skipOpcode, Consumer<InstructionBuilder> thenBody,
			Consumer<InstructionBuilder> elseBody) {
		LabelNode elseLabel = newLabel();
		LabelNode end = newLabel();
		jump(skipOpcode, elseLabel);
		thenBody.accept(this);
		jump(Opcodes.GOTO, end);
		mark(elseLabel);
		elseBody.accept(this);
		return mark(end);
	}

	/**
	 * Condition-at-bottom loop: {@code body} runs, then {@code condition} is emitted and
	 * {@code backOpcode} jumps back to the body while it fires. {@code condition} should push the
	 * comparison operands and {@code backOpcode} is the branch that continues the loop
	 * (e.g. {@code IF_ICMPLT}). The condition is evaluated before the first body execution.
	 */
	default InstructionBuilder whileLoop(Consumer<InstructionBuilder> condition, int backOpcode,
			Consumer<InstructionBuilder> body) {
		LabelNode bodyLabel = newLabel();
		LabelNode condLabel = newLabel();
		jump(Opcodes.GOTO, condLabel);
		mark(bodyLabel);
		body.accept(this);
		mark(condLabel);
		condition.accept(this);
		return jump(backOpcode, bodyLabel);
	}

	// --- 完成 ---

	/**
	 * Returns the assembled method body (instructions plus any {@code tryCatch} handler table). May be
	 * called <strong>once</strong> per instance; a second call throws {@link IllegalStateException},
	 * because applying the result moves the nodes into a method. Use {@link #buildCopy()} for reusable
	 * clones.
	 */
	com.peco2282.obfaryn.bytecode.asm.BuiltMethod build();

	/**
	 * Returns an independent clone of the method body assembled so far, with fresh labels remapped
	 * consistently across both the instructions and the handler table. Unlike {@link #build()} it may
	 * be called repeatedly and does not consume the builder, so the same body can be injected at
	 * several sites.
	 */
	BuiltMethod buildCopy();

	/** Creates a new builder instance. */
	static InstructionBuilder create() {
		return new InstructionBuilderImpl();
	}
}
