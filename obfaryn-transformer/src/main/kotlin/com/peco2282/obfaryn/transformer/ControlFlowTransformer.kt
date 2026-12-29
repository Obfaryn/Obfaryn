package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.TransformerReport
import com.peco2282.obfaryn.bytecode.asm.buildMethod
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import org.objectweb.asm.tree.analysis.Analyzer
import java.util.Collections
import java.util.Random
import java.util.WeakHashMap

/** Uses keyed dispatch or direct-branch block layout changes without an interpreter. */
class ControlFlowTransformer(private val random: Random, private val lightweight: Boolean = false) : Transformer {
  override val isolatedBodyFeature = BodyFeature.CONTROL_FLOW
  override val transformedCount: Int get() = count
  override val id = StandardPassIds.CONTROL_FLOW
  override val order = 35
  override val requiresFrameRecomputation = true
  var count = 0
    private set
  private val flattened = Collections.newSetFromMap(WeakHashMap<MethodNode, Boolean>())
  private var dispatchedMethods = 0L
  private var rearrangedMethods = 0L

  override fun report() = TransformerReport(id, mapOf(
    "dispatchedMethods" to dispatchedMethods, "rearrangedMethods" to rearrangedMethods,
  ))

  override fun skipReason(context: ObfuscationContext, owner: ClassNode,
    method: MethodNode): String = when {
    method.name.startsWith('<') -> "constructor-or-class-initializer"
    method.instructions.size() > 10000 -> "control-flow-instruction-limit"
    method.access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) != 0 -> "no-bytecode-body"
    method.instructions.none { it is JumpInsnNode || it is TableSwitchInsnNode || it is LookupSwitchInsnNode } && method.tryCatchBlocks.isEmpty() -> "no-control-flow-edges"
    else -> "unsupported-control-flow-shape-or-block-limit"
  }

  override fun transform(context: ObfuscationContext) {
    count = 0
    dispatchedMethods = 0
    rearrangedMethods = 0
    for (owner in context.classes.values) for (method in owner.methods) {
      if (context.transformationPolicy.canTransformBody(owner, method, BodyFeature.CONTROL_FLOW)) {
        val mode = context.transformationPolicy.controlFlowMode(owner, method)
        if (mode == ControlFlowMode.NONE) continue
        val light = mode == ControlFlowMode.LIGHT ||
          mode == ControlFlowMode.INHERIT && lightweight
        normalizeDegenerateSwitches(method)
        if (!light) flatten(context, owner, method)
        if (method !in flattened) rearrange(method)
      }
    }
  }

  /**
   * Rewrite a degenerate switch with no case labels (only a default) into the equivalent
   * `POP; GOTO default`. javac emits a zero-case `lookupswitch` for `switch (x) { default: ... }`;
   * carrying that switch through a block-layout change produced a form the JVM verifier rejects with
   * "Bad instruction", whereas the pop-and-branch form is an ordinary edge the rearranger and
   * flattener already handle. Behavior is preserved: a switch with no cases always pops its selector
   * and branches to its default.
   */
  private fun normalizeDegenerateSwitches(method: MethodNode) {
    val instructions = method.instructions
    for (node in instructions.toArray()) {
      val default = when (node) {
        is LookupSwitchInsnNode -> node.dflt.takeIf { node.labels.isEmpty() }
        is TableSwitchInsnNode -> node.dflt.takeIf { node.labels.isEmpty() }
        else -> null
      } ?: continue
      instructions.insertBefore(node, InsnNode(Opcodes.POP))
      instructions.set(node, JumpInsnNode(Opcodes.GOTO, default))
    }
  }

  private fun rearrange(method: MethodNode) {
    if (method in flattened || method.name.startsWith('<') || method.instructions.size() > 10000 ||
      method.access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) != 0) return
    val original = method.instructions.toArray().filterNot { it is FrameNode }
    if (original.any { it.opcode == Opcodes.JSR || it.opcode == Opcodes.RET }) return
    val positions = original.withIndex().associate { it.value to it.index }
    val leaders = sortedSetOf(0)
    var edges = 0
    for ((index, node) in original.withIndex()) {
      val targets = when (node) {
        is JumpInsnNode -> listOf(node.label)
        is TableSwitchInsnNode -> node.labels + node.dflt
        is LookupSwitchInsnNode -> node.labels + node.dflt
        else -> emptyList()
      }
      if (targets.isNotEmpty()) {
        edges++
        for (label in targets) leaders += positions[label] ?: return
      }
      if (targets.isNotEmpty() || node.opcode in Opcodes.IRETURN..Opcodes.RETURN || node.opcode == Opcodes.ATHROW) {
        if (index + 1 < original.size) leaders += index + 1
      }
    }
    // Exception boundaries are leaders so each block has one unchanged ordered handler set.
    val handlers = method.tryCatchBlocks.toList()
    for (handler in handlers) {
      leaders += positions[handler.start] ?: return
      leaders += positions[handler.end] ?: return
      leaders += positions[handler.handler] ?: return
    }
    if (edges == 0 && handlers.isEmpty() || leaders.size !in 2..256) return
    if (handlers.size.toLong() * leaders.size > 60000) return
    val starts = leaders.toList()
    val blocks = starts.mapIndexed { index, start ->
      original.subList(start, starts.getOrElse(index + 1) { original.size })
    }
    val entries = Array(blocks.size) { LabelNode() }
    val exits = Array(blocks.size) { LabelNode() }
    val rewrittenHandlers = mutableListOf<TryCatchBlockNode>()
    // Keep original exception-table priority, including overlapping catches and finally.
    for (handler in handlers) for (index in blocks.indices) {
      val start = starts[index]
      if (start >= positions.getValue(handler.start) && start < positions.getValue(handler.end) &&
        blocks[index].any { it.opcode >= 0 }) {
        rewrittenHandlers += TryCatchBlockNode(entries[index], exits[index], handler.handler, handler.type).apply {
          fun copy(annotations: List<TypeAnnotationNode>?) = annotations?.map { annotation ->
            TypeAnnotationNode(annotation.typeRef, annotation.typePath, annotation.desc).also { annotation.accept(it) }
          }?.toMutableList()
          visibleTypeAnnotations = copy(handler.visibleTypeAnnotations)
          invisibleTypeAnnotations = copy(handler.invisibleTypeAnnotations)
        }
      }
    }
    val labels = original.filterIsInstance<LabelNode>().associateWith { LabelNode() }
    val output = InsnList()
    output.add(JumpInsnNode(Opcodes.GOTO, entries[0]))
    val order = blocks.indices.toMutableList().also { it.shuffle(random) }
    if (order == blocks.indices.toList()) Collections.rotate(order, 1)
    for (index in order) {
      output.add(entries[index])
      val nodes = blocks[index]
      for (node in nodes) output.add(node.clone(labels))
      output.add(exits[index])
      val last = nodes.lastOrNull { it.opcode >= 0 }
      // Preserve each original fall-through edge, including its operand stack and local types.
      if (last !is TableSwitchInsnNode && last !is LookupSwitchInsnNode &&
        last?.opcode != Opcodes.GOTO && last?.opcode !in Opcodes.IRETURN..Opcodes.RETURN &&
        last?.opcode != Opcodes.ATHROW && index + 1 < blocks.size) {
        output.add(JumpInsnNode(Opcodes.GOTO, entries[index + 1]))
      }
    }
    for (handler in rewrittenHandlers) handler.handler = labels.getValue(handler.handler)
    method.tryCatchBlocks = rewrittenHandlers
    method.instructions.clear()
    method.instructions.add(output)
    method.localVariables?.clear()
    method.visibleLocalVariableAnnotations?.clear()
    method.invisibleLocalVariableAnnotations?.clear()
    flattened.add(method)
    rearrangedMethods++
    count += edges + handlers.size
  }

  @Suppress("UnnecessaryVariable")
  private fun flatten(context: ObfuscationContext, owner: ClassNode, method: MethodNode) {
    if (method in flattened) return
    if (method.name.startsWith('<') || method.instructions.size() < 2 || method.instructions.size() > 10000 ||
      method.tryCatchBlocks.isNotEmpty() || method.access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) != 0) return

    val original = method.instructions.toArray().filterNot { it is FrameNode }
    if (original.any { it.opcode == Opcodes.JSR || it.opcode == Opcodes.RET }) return
    val jumps = original.filterIsInstance<JumpInsnNode>()
    val switches = original.filter { it is TableSwitchInsnNode || it is LookupSwitchInsnNode }
    if (jumps.isEmpty() && switches.isEmpty()) return

    val parameterKinds = mutableMapOf<Int, Int>()
    var parameterSlots = 0
    if (method.access and Opcodes.ACC_STATIC == 0) parameterKinds[parameterSlots++] = Opcodes.ALOAD
    Type.getArgumentTypes(method.desc).forEach { type ->
      parameterKinds[parameterSlots] = when (type.sort) {
        Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> Opcodes.ILOAD
        Type.FLOAT -> Opcodes.FLOAD
        Type.LONG -> Opcodes.LLOAD
        Type.DOUBLE -> Opcodes.DLOAD
        else -> Opcodes.ALOAD
      }
      parameterSlots += type.size
    }
    val localKinds = linkedMapOf<Int, Int>()
    fun local(slot: Int, kind: Int): Boolean {
      if (slot < parameterSlots) return parameterKinds[slot] == kind
      val previous = localKinds.putIfAbsent(slot, kind)
      return previous == null || previous == kind
    }
    for (node in original) when (node) {
      is IincInsnNode -> if (!local(node.`var`, Opcodes.ILOAD)) return
      is VarInsnNode -> {
        val kind = when (node.opcode) {
          Opcodes.ILOAD, Opcodes.ISTORE -> Opcodes.ILOAD
          Opcodes.FLOAD, Opcodes.FSTORE -> Opcodes.FLOAD
          Opcodes.LLOAD, Opcodes.LSTORE -> Opcodes.LLOAD
          Opcodes.DLOAD, Opcodes.DSTORE -> Opcodes.DLOAD
          Opcodes.ALOAD, Opcodes.ASTORE -> Opcodes.ALOAD
          else -> continue
        }
        if (!local(node.`var`, kind)) return
      }
    }

    val positions = original.withIndex().associate { it.value to it.index }
    val leaders = sortedSetOf(0)
    for (jump in jumps) {
      leaders += positions[jump.label] ?: return
      val next = positions.getValue(jump) + 1
      if (next < original.size) leaders += next
    }
    for (node in switches) {
      val labels = when (node) {
        is TableSwitchInsnNode -> node.labels + node.dflt
        is LookupSwitchInsnNode -> node.labels + node.dflt
        else -> error("Not a switch")
      }
      for (label in labels) leaders += positions[label] ?: return
      val next = positions.getValue(node) + 1
      if (next < original.size) leaders += next
    }
    val starts = leaders.toList()
    if (starts.size !in 2..256) return
    // Compute actual limits instead of allocating an instruction-count-sized stack for every
    // analysis frame. Earlier passes can leave the original limits stale.
    val savedMaxStack = method.maxStack
    val savedMaxLocals = method.maxLocals
    val frames = try {
      Analyzer(ReferenceTypeInterpreter()).analyzeAndComputeMaxs(owner.name, method)
    } catch (_: Exception) {
      method.maxStack = savedMaxStack
      method.maxLocals = savedMaxLocals
      return
    }
    val computedMaxLocals = method.maxLocals
    // Eligibility analysis must not mutate methods that we ultimately leave untouched.
    method.maxStack = savedMaxStack
    method.maxLocals = savedMaxLocals
    if (starts.any { start ->
        val instruction = original[start]
        val frame = frames[method.instructions.indexOf(instruction)]
        frame == null || frame.stackSize != 0
      }) return
    val localRepairs = DispatchedLocals.repairs(context, owner, method, frames) ?: return
    val blocks = starts.mapIndexed { index, start ->
      original.subList(start, starts.getOrElse(index + 1) { original.size })
    }
    for ((blockIndex, nodes) in blocks.withIndex()) {
      val last = nodes.getOrNull(nodes.indexOfLast { it.opcode >= 0 })
      if (last is JumpInsnNode && last.opcode != Opcodes.GOTO && blockIndex + 1 >= blocks.size) return
      if (last !is JumpInsnNode && last !is TableSwitchInsnNode && last !is LookupSwitchInsnNode &&
        last?.opcode !in Opcodes.IRETURN..Opcodes.RETURN &&
        last?.opcode != Opcodes.ATHROW && blockIndex + 1 >= blocks.size) return
    }
    val blockAt = IntArray(original.size)
    blocks.forEachIndexed { block, nodes -> nodes.forEach { blockAt[positions.getValue(it)] = block } }
    fun target(label: LabelNode): Int = blockAt[positions[label] ?: error("Missing jump target")]

    val usedStates = hashSetOf<Int>()
    val states = IntArray(blocks.size) {
      var value: Int
      do value = random.nextInt() while (value == 0 || !usedStates.add(value))
      value
    }
    val maskLocal = computedMaxLocals
    val stateLocal = computedMaxLocals + 1
    method.maxLocals = computedMaxLocals + 2
    val dispatch = LabelNode()
    val defaultCase = LabelNode()
    val caseLabels = Array(blocks.size) { LabelNode() }
    val output = InsnList()

    // Keep the dispatcher state encoded in a separate local. Recovering edges now requires local
    // value/data-flow analysis rather than treating each switch case as the raw stored state.
    fun InsnList.route(block: Int) {
      var edgeMask: Int
      do edgeMask = random.nextInt() while (edgeMask == 0)
      add(buildMethod {
        ldc(edgeMask)
        varInsn(Opcodes.ISTORE, maskLocal); varInsn(Opcodes.ILOAD, maskLocal)
        ldc(states[block]); insn(Opcodes.IXOR); varInsn(Opcodes.ISTORE, stateLocal)
        jump(Opcodes.GOTO, dispatch)
      }.instructions())
    }

    // The dispatcher establishes this state for the entire block. Bind payloads to it rather
    // than adding another expression whose operands are all constants.
    fun InsnList.emit(node: AbstractInsnNode, block: Int) {
      val repair = localRepairs[node]
      if (repair != null) {
        if (repair.opcode == Opcodes.CHECKCAST) add(node)
        add(repair)
        return
      }
      val value: Number? = when (node) {
        is LdcInsnNode -> node.cst as? Number
        is IntInsnNode -> if (node.opcode in Opcodes.BIPUSH..Opcodes.SIPUSH) node.operand else null
        is InsnNode -> when (node.opcode) {
          in Opcodes.ICONST_2..Opcodes.ICONST_5 -> node.opcode - Opcodes.ICONST_0
          Opcodes.FCONST_2 -> 2.0f
          else -> null
        }
        else -> null
      }
      if (value == null || value is Int && value in -1..1 || value is Long && value in -1L..1L) {
        add(node)
        return
      }
      when (value) {
        is Int, is Float -> {
          val bits = if (value is Float) value.toRawBits() else value.toInt()
          add(buildMethod {
            varInsn(Opcodes.ILOAD, stateLocal); varInsn(Opcodes.ILOAD, maskLocal); insn(Opcodes.IXOR)
            ldc(bits xor states[block]); insn(Opcodes.IXOR)
            if (value is Float) invokeStatic("java/lang/Float", "intBitsToFloat", "(I)F")
          }.instructions())
        }
        is Long, is Double -> {
          val bits = if (value is Double) value.toRawBits() else value.toLong()
          add(buildMethod {
            varInsn(Opcodes.ILOAD, stateLocal); varInsn(Opcodes.ILOAD, maskLocal); insn(Opcodes.IXOR)
            insn(Opcodes.I2L)
            ldc(bits xor states[block].toLong()); insn(Opcodes.LXOR)
            if (value is Double) invokeStatic("java/lang/Double", "longBitsToDouble", "(J)D")
          }.instructions())
        }
        else -> add(node)
      }
    }

    for ((slot, kind) in localKinds) {
      when (kind) {
        Opcodes.ILOAD -> output.add(InsnNode(Opcodes.ICONST_0))
        Opcodes.FLOAD -> output.add(InsnNode(Opcodes.FCONST_0))
        Opcodes.LLOAD -> output.add(InsnNode(Opcodes.LCONST_0))
        Opcodes.DLOAD -> output.add(InsnNode(Opcodes.DCONST_0))
        Opcodes.ALOAD -> output.add(InsnNode(Opcodes.ACONST_NULL))
      }
      output.add(VarInsnNode(when (kind) {
        Opcodes.ILOAD -> Opcodes.ISTORE
        Opcodes.FLOAD -> Opcodes.FSTORE
        Opcodes.LLOAD -> Opcodes.LSTORE
        Opcodes.DLOAD -> Opcodes.DSTORE
        else -> Opcodes.ASTORE
      }, slot))
    }
    output.route(0)
    val blockOrder = blocks.indices.toMutableList().also { it.shuffle(random) }
    for (blockIndex in blockOrder) {
      output.add(caseLabels[blockIndex])
      val nodes = blocks[blockIndex]
      val lastExecutable = nodes.indexOfLast { it.opcode >= 0 }
      for ((nodeIndex, node) in nodes.withIndex()) {
        if (nodeIndex == lastExecutable && (node is TableSwitchInsnNode || node is LookupSwitchInsnNode)) {
          val routes = linkedMapOf<LabelNode, LabelNode>()
          fun edge(label: LabelNode): LabelNode = routes.getOrPut(label) { LabelNode() }
          when (node) {
            is TableSwitchInsnNode -> output.add(TableSwitchInsnNode(node.min, node.max,
              edge(node.dflt), *node.labels.map(::edge).toTypedArray()))
            is LookupSwitchInsnNode -> output.add(LookupSwitchInsnNode(edge(node.dflt),
              node.keys.toIntArray(), node.labels.map(::edge).toTypedArray()))
          }
          for ((destination, trampoline) in routes) {
            output.add(trampoline)
            output.route(target(destination))
          }
        } else if (nodeIndex != lastExecutable || node !is JumpInsnNode) {
          output.emit(node, blockIndex)
        } else if (node.opcode == Opcodes.GOTO) {
          output.route(target(node.label))
        } else {
          val taken = LabelNode()
          output.add(JumpInsnNode(node.opcode, taken))
          output.route(blockIndex + 1)
          output.add(taken)
          output.route(target(node.label))
        }
      }
      val terminal = nodes.getOrNull(lastExecutable)?.opcode
      if (terminal !in Opcodes.IRETURN..Opcodes.RETURN && terminal != Opcodes.ATHROW &&
        nodes.getOrNull(lastExecutable) !is JumpInsnNode &&
        nodes.getOrNull(lastExecutable) !is TableSwitchInsnNode &&
        nodes.getOrNull(lastExecutable) !is LookupSwitchInsnNode) {
        output.route(blockIndex + 1)
      }
    }

    output.add(dispatch)
    output.add(VarInsnNode(Opcodes.ILOAD, stateLocal))
    output.add(VarInsnNode(Opcodes.ILOAD, maskLocal))
    output.add(InsnNode(Opcodes.IXOR))
    val sorted = blocks.indices.sortedBy { states[it] }
    output.add(LookupSwitchInsnNode(defaultCase, sorted.map { states[it] }.toIntArray(),
      sorted.map { caseLabels[it] }.toTypedArray()))
    output.add(defaultCase)
    output.add(buildMethod {
      typeInsn(Opcodes.NEW, "java/lang/IllegalStateException"); insn(Opcodes.DUP)
      invokeSpecial("java/lang/IllegalStateException", "<init>", "()V"); insn(Opcodes.ATHROW)
    }.instructions())

    method.instructions.clear()
    method.instructions.add(output)
    method.localVariables?.clear()
    flattened.add(method)
    dispatchedMethods++
    count += jumps.size + switches.size
  }
}
