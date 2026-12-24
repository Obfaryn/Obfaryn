package com.peco2282.obfaryn.bytecode.asm;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Consumer;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

final class InstructionBuilderImpl implements InstructionBuilder {

	private final InsnList insns = new InsnList();
	private final List<TryCatchBlockNode> tryCatchBlocks = new ArrayList<TryCatchBlockNode>();
	private boolean built = false;

	private void append(AbstractInsnNode node) {
		if (built) throw new IllegalStateException("Already built; this builder is consumed");
		insns.add(node);
	}

	@Override
	public LabelNode newLabel() {
		return new LabelNode();
	}

	@Override
	public InstructionBuilder mark(LabelNode label) {
		append(label);
		return this;
	}

	@Override
	public InstructionBuilder jump(int opcode, LabelNode label) {
		append(new JumpInsnNode(opcode, label));
		return this;
	}

	@Override
	public InstructionBuilder insn(int opcode) {
		append(new InsnNode(opcode));
		return this;
	}

	@Override
	public InstructionBuilder intInsn(int opcode, int operand) {
		append(new IntInsnNode(opcode, operand));
		return this;
	}

	@Override
	public InstructionBuilder varInsn(int opcode, int index) {
		append(new VarInsnNode(opcode, index));
		return this;
	}

	@Override
	public InstructionBuilder typeInsn(int opcode, String internalName) {
		append(new TypeInsnNode(opcode, internalName));
		return this;
	}

	@Override
	public InstructionBuilder fieldInsn(int opcode, String owner, String name, String desc) {
		append(new FieldInsnNode(opcode, owner, name, desc));
		return this;
	}

	@Override
	public InstructionBuilder methodInsn(int opcode, String owner, String name, String desc, boolean itf) {
		append(new MethodInsnNode(opcode, owner, name, desc, itf));
		return this;
	}

	@Override
	public InstructionBuilder ldc(Object value) {
		append(new LdcInsnNode(value));
		return this;
	}

	@Override
	public InstructionBuilder iinc(int var, int increment) {
		append(new IincInsnNode(var, increment));
		return this;
	}

	@Override
	public InstructionBuilder invokeDynamic(String name, String desc, Handle bootstrapMethod, Object... bootstrapArgs) {
		append(new InvokeDynamicInsnNode(name, desc, bootstrapMethod, bootstrapArgs));
		return this;
	}

	@Override
	public InstructionBuilder multiANewArray(String desc, int dimensions) {
		append(new MultiANewArrayInsnNode(desc, dimensions));
		return this;
	}

	@Override
	public InstructionBuilder lookupSwitch(Consumer<SwitchBuilder> config) {
		SwitchCollector c = new SwitchCollector();
		config.accept(c);

		LabelNode defaultLabel = newLabel();
		LabelNode end = newLabel();

		// LOOKUPSWITCH requires keys in ascending order; TreeMap gives us that.
		int n = c.cases.size();
		int[] keys = new int[n];
		List<LabelNode> caseLabels = new ArrayList<LabelNode>(n);
		List<Consumer<InstructionBuilder>> bodies = new ArrayList<Consumer<InstructionBuilder>>(n);
		int i = 0;
		for (Map.Entry<Integer, Consumer<InstructionBuilder>> e : c.cases.entrySet()) {
			keys[i] = e.getKey().intValue();
			LabelNode l = newLabel();
			caseLabels.add(l);
			bodies.add(e.getValue());
			i++;
		}
		LabelNode[] labelArray = caseLabels.toArray(new LabelNode[0]);
		append(new LookupSwitchInsnNode(defaultLabel, keys, labelArray));

		emitCaseBodies(caseLabels, bodies, defaultLabel, c.defaultBody, end);
		return mark(end);
	}

	@Override
	public InstructionBuilder tableSwitch(int min, int max, Consumer<SwitchBuilder> config) {
		if (min > max) throw new IllegalArgumentException("min > max: " + min + " > " + max);
		SwitchCollector c = new SwitchCollector();
		config.accept(c);

		LabelNode defaultLabel = newLabel();
		LabelNode end = newLabel();

		// Compute the span in 64-bit arithmetic: max - min + 1 overflows int for wide ranges
		// (e.g. [0, Integer.MAX_VALUE] wraps negative -> NegativeArraySizeException; [MIN, MAX]
		// yields 0). A tableSwitch dense table must also fit a method body, so reject absurd spans.
		long span64 = (long) max - (long) min + 1L;
		if (span64 > 0x10000L) {
			throw new IllegalArgumentException(
				"tableSwitch range [" + min + ", " + max + "] spans " + span64
					+ " entries, too large for a dense switch table");
		}
		int span = (int) span64;
		LabelNode[] table = new LabelNode[span];
		// Distinct case labels only for keys that have a body; others point at default.
		List<LabelNode> caseLabels = new ArrayList<LabelNode>();
		List<Consumer<InstructionBuilder>> bodies = new ArrayList<Consumer<InstructionBuilder>>();
		for (Map.Entry<Integer, Consumer<InstructionBuilder>> e : c.cases.entrySet()) {
			int key = e.getKey().intValue();
			if (key < min || key > max) {
				throw new IllegalArgumentException("tableSwitch key " + key + " outside [" + min + ", " + max + "]");
			}
			LabelNode l = newLabel();
			table[key - min] = l;
			caseLabels.add(l);
			bodies.add(e.getValue());
		}
		for (int k = 0; k < span; k++) {
			if (table[k] == null) table[k] = defaultLabel;
		}
		append(new TableSwitchInsnNode(min, max, defaultLabel, table));

		emitCaseBodies(caseLabels, bodies, defaultLabel, c.defaultBody, end);
		return mark(end);
	}

	private void emitCaseBodies(List<LabelNode> caseLabels, List<Consumer<InstructionBuilder>> bodies,
			LabelNode defaultLabel, Consumer<InstructionBuilder> defaultBody, LabelNode end) {
		for (int j = 0; j < caseLabels.size(); j++) {
			mark(caseLabels.get(j));
			bodies.get(j).accept(this);
			jump(Opcodes.GOTO, end); // break-equivalent
		}
		mark(defaultLabel);
		if (defaultBody != null) {
			defaultBody.accept(this);
		}
		// default falls through to end
	}

	@Override
	public InstructionBuilder tryCatch(Consumer<InstructionBuilder> body, String exceptionType,
			Consumer<InstructionBuilder> handler) {
		LabelNode start = newLabel();
		LabelNode endProtected = newLabel();
		LabelNode handlerLabel = newLabel();
		LabelNode after = newLabel();

		mark(start);
		body.accept(this);
		mark(endProtected);
		jump(Opcodes.GOTO, after); // skip the handler on normal completion
		mark(handlerLabel);
		handler.accept(this);
		mark(after);

		tryCatchBlocks.add(new TryCatchBlockNode(start, endProtected, handlerLabel, exceptionType));
		return this;
	}

	@Override
	public BuiltMethod build() {
		if (built) throw new IllegalStateException("Already built; use buildCopy() for reuse");
		built = true;
		return new BuiltMethod(insns, new ArrayList<TryCatchBlockNode>(tryCatchBlocks));
	}

	@Override
	public BuiltMethod buildCopy() {
		// buildCopy() is the reuse path and must run before the consuming build(): once build() has
		// handed the shared instruction list to a BuiltMethod (whose applyTo moves it out, emptying
		// the list), a later buildCopy() would iterate an empty list and return a corrupt body.
		if (built) throw new IllegalStateException("Already built; buildCopy() must run before build()");
		Map<LabelNode, LabelNode> labelMap = new IdentityHashMap<LabelNode, LabelNode>();
		for (AbstractInsnNode node = insns.getFirst(); node != null; node = node.getNext()) {
			if (node instanceof LabelNode) {
				labelMap.put((LabelNode) node, new LabelNode());
			}
		}
		InsnList copy = new InsnList();
		for (AbstractInsnNode node = insns.getFirst(); node != null; node = node.getNext()) {
			copy.add(node.clone(labelMap));
		}
		List<TryCatchBlockNode> tcbCopy = new ArrayList<TryCatchBlockNode>(tryCatchBlocks.size());
		for (TryCatchBlockNode tcb : tryCatchBlocks) {
			tcbCopy.add(new TryCatchBlockNode(
					labelMap.get(tcb.start), labelMap.get(tcb.end), labelMap.get(tcb.handler), tcb.type));
		}
		return new BuiltMethod(copy, tcbCopy);
	}

	/** Records switch cases; sorted by key so LOOKUPSWITCH ordering is correct. */
	private static final class SwitchCollector implements SwitchBuilder {
		final SortedMap<Integer, Consumer<InstructionBuilder>> cases =
				new TreeMap<Integer, Consumer<InstructionBuilder>>();
		Consumer<InstructionBuilder> defaultBody;

		@Override
		public SwitchBuilder on(int key, Consumer<InstructionBuilder> body) {
			if (cases.containsKey(Integer.valueOf(key))) {
				throw new IllegalArgumentException("duplicate switch key " + key);
			}
			cases.put(Integer.valueOf(key), body);
			return this;
		}

		@Override
		public SwitchBuilder otherwise(Consumer<InstructionBuilder> body) {
			if (defaultBody != null) throw new IllegalStateException("default case already set");
			defaultBody = body;
			return this;
		}
	}
}
