/*
 * API · control-flow graph.
 *
 * A minimal, read-only control-flow graph (CFG) over a single `MethodNode`, published so that both
 * Obfaryn's own transformation passes and external recipes (OSS and Pro alike) can ask "which block
 * flows to which, and why" without re-walking the raw instruction list. This is a generation-side
 * structural tool, not a decompilation or recovery feature: it carries no obfuscation or protection
 * policy.
 *
 * Scope (initial): fall-through, unconditional/conditional jumps, `tableswitch`/`lookupswitch`,
 * `return`/`athrow` terminals, exception-handler edges, and explicit unreachable-block detection.
 * Not modelled: SSA/value analysis, dominators/loops, and the deprecated `jsr`/`ret` subroutines
 * (construction is refused for a method that uses them rather than returning a wrong graph).
 */
package com.peco2282.obfaryn.api.cfg

import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TableSwitchInsnNode

/**
 * The kind of control transfer a [ControlFlowEdge] represents. `return`/`athrow` terminals have no
 * successor and so produce no edge.
 */
enum class EdgeKind {
  /** Falls straight into the next block (the instruction after a non-jumping block tail). */
  FALL_THROUGH,

  /** An unconditional `goto` to its single target. */
  UNCONDITIONAL,

  /** One side of a conditional jump (`ifxx`/`if_icmpxx`/`if_acmpxx`/`ifnull`/`ifnonnull`). */
  CONDITIONAL,

  /** One case or the `default` of a `tableswitch`/`lookupswitch`. */
  SWITCH,

  /** From a block inside a `try` range to a `catch`/`finally` handler entry. */
  EXCEPTION,
}

/**
 * A control-flow edge from [from] to [to] of the given [kind]. For an [EdgeKind.EXCEPTION] edge,
 * [handlerType] is the caught type in JVM internal form (e.g. `java/lang/Exception`), or `null` for
 * a `finally`/catch-all handler; it is `null` for every non-exception edge.
 *
 * @property from the source block.
 * @property to the target block.
 * @property kind why control moves along this edge.
 * @property handlerType the handler's caught type for an exception edge, else `null`.
 */
class ControlFlowEdge internal constructor(
  val from: BasicBlock,
  val to: BasicBlock,
  val kind: EdgeKind,
  val handlerType: String? = null,
) {
  override fun toString(): String =
    "Edge(${from.index}->${to.index}, $kind${if (handlerType != null) ", $handlerType" else ""})"
}

/**
 * A basic block: a maximal run of instructions entered only at its first instruction and left only
 * at its last. [instructions] are references into the original method (not copies), in document
 * order, and include pseudo-nodes (labels, line numbers, frames); leader and terminal decisions look
 * only at real instructions (opcode `>= 0`).
 *
 * @property index stable position of this block in the owning graph's [ControlFlowGraph.blocks],
 *   assigned in document order (ascending by the block's first instruction).
 * @property instructions the block's instruction nodes, in document order.
 */
class BasicBlock internal constructor(
  val index: Int,
  val instructions: List<AbstractInsnNode>,
) {
  internal val mutableSuccessors = mutableListOf<ControlFlowEdge>()
  internal val mutablePredecessors = mutableListOf<ControlFlowEdge>()

  internal var entryFlag = false
  internal var reachableFlag = false

  /** Outgoing edges, in a stable order (fall-through/jump order, then switch cases, then exceptions). */
  val successors: List<ControlFlowEdge> get() = mutableSuccessors

  /** Incoming edges. Order follows the owning blocks' [index] order. */
  val predecessors: List<ControlFlowEdge> get() = mutablePredecessors

  /** The first instruction node (may be a pseudo-node such as a label). */
  val first: AbstractInsnNode get() = instructions.first()

  /** The last **real** instruction (opcode `>= 0`) that ends the block, or `null` if it has none. */
  val last: AbstractInsnNode? get() = instructions.lastOrNull { it.opcode >= 0 }

  /** Whether this is the method's entry block (contains the first instruction). */
  val isEntry: Boolean get() = entryFlag

  /** Whether this block ends the method: its last real instruction is a `return` or `athrow`. */
  val isExit: Boolean get() = last?.opcode?.let { it in RETURN_OPCODES } ?: false

  /** Whether this block is reachable from the entry via forward edges (exception edges included). */
  val isReachable: Boolean get() = reachableFlag

  override fun toString(): String = "Block#$index[${instructions.size} nodes]"

  internal companion object {
    val RETURN_OPCODES = intArrayOf(
      Opcodes.IRETURN, Opcodes.LRETURN, Opcodes.FRETURN, Opcodes.DRETURN,
      Opcodes.ARETURN, Opcodes.RETURN, Opcodes.ATHROW,
    )
  }
}

/**
 * The control-flow graph of one method, built by [of]/[ofOrNull] and immutable thereafter. Blocks
 * are listed in document order (so [entry], when present, is `blocks.first()`). The graph is a
 * snapshot: editing the method's instruction list afterwards invalidates it and it must be rebuilt.
 *
 * @property blocks all basic blocks, in ascending [BasicBlock.index] (document) order.
 * @property entry the entry block, or `null` for a body-less or empty method.
 * @property unreachable the blocks not reachable from [entry] (a subset of [blocks]).
 */
class ControlFlowGraph private constructor(
  val blocks: List<BasicBlock>,
  val entry: BasicBlock?,
  val unreachable: List<BasicBlock>,
) {
  // Identity index from each instruction to its block, built once on first lookup. Without it,
  // blockContaining is O(method size) per call, so mapping many instructions (e.g. every jump
  // target) to their blocks is quadratic in method size.
  private val blockByInsn: java.util.IdentityHashMap<AbstractInsnNode, BasicBlock> by lazy {
    val index = java.util.IdentityHashMap<AbstractInsnNode, BasicBlock>()
    for (block in blocks) for (insn in block.instructions) index[insn] = block
    index
  }

  /**
   * The block that contains [insn], or `null` if [insn] is not an instruction of the method this
   * graph was built from.
   */
  fun blockContaining(insn: AbstractInsnNode): BasicBlock? = blockByInsn[insn]

  companion object {
    /**
     * Builds the CFG of [method] without modifying it. Throws [IllegalArgumentException] if the
     * method uses the deprecated `jsr`/`ret` subroutine instructions, which are not modelled; use
     * [ofOrNull] to get `null` in that case instead of an exception.
     */
    fun of(method: MethodNode): ControlFlowGraph =
      ofOrNull(method)
        ?: throw IllegalArgumentException("Cannot build a CFG for a method using jsr/ret subroutines")

    /**
     * Like [of], but returns `null` for a method using `jsr`/`ret` (the one case [of] rejects)
     * rather than throwing. A body-less or empty method still yields an empty graph (not `null`).
     */
    fun ofOrNull(method: MethodNode): ControlFlowGraph? {
      val insns = method.instructions.toArray()
      if (insns.any { it.opcode == Opcodes.JSR || it.opcode == Opcodes.RET }) return null
      if (insns.isEmpty()) return ControlFlowGraph(emptyList(), null, emptyList())

      // Position of each node for leader/range arithmetic (identity-keyed, so duplicate opcodes are
      // distinguished). Deterministic: positions follow document order.
      val positionOf = HashMap<AbstractInsnNode, Int>(insns.size * 2)
      for (i in insns.indices) positionOf[insns[i]] = i

      val leaders = sortedSetOf(0)
      fun leaderAt(label: LabelNode) { positionOf[label]?.let { leaders.add(it) } }

      for (i in insns.indices) {
        val insn = insns[i]
        when (insn) {
          is JumpInsnNode -> {
            leaderAt(insn.label)
            if (i + 1 < insns.size) leaders.add(i + 1)
          }
          is TableSwitchInsnNode -> {
            leaderAt(insn.dflt)
            insn.labels.forEach { leaderAt(it) }
            if (i + 1 < insns.size) leaders.add(i + 1)
          }
          is LookupSwitchInsnNode -> {
            leaderAt(insn.dflt)
            insn.labels.forEach { leaderAt(it) }
            if (i + 1 < insns.size) leaders.add(i + 1)
          }
          else ->
            if (insn.opcode in BasicBlock.RETURN_OPCODES && i + 1 < insns.size) leaders.add(i + 1)
        }
      }
      // Exception boundaries are leaders too (start/end/handler), matching the existing passes.
      for (tcb in method.tryCatchBlocks.orEmpty()) {
        leaderAt(tcb.start)
        leaderAt(tcb.end)
        leaderAt(tcb.handler)
      }

      val leaderList = leaders.toList()
      val blocks = ArrayList<BasicBlock>(leaderList.size)
      val blockStartingAt = HashMap<Int, BasicBlock>(leaderList.size * 2)
      for (bi in leaderList.indices) {
        val start = leaderList[bi]
        val end = if (bi + 1 < leaderList.size) leaderList[bi + 1] else insns.size
        val block = BasicBlock(bi, insns.asList().subList(start, end).toList())
        blocks.add(block)
        blockStartingAt[start] = block
      }

      fun blockAtLabel(label: LabelNode): BasicBlock? =
        positionOf[label]?.let { blockStartingAt[it] }

      fun addEdge(from: BasicBlock, to: BasicBlock, kind: EdgeKind, handlerType: String? = null) {
        val edge = ControlFlowEdge(from, to, kind, handlerType)
        from.mutableSuccessors.add(edge)
        to.mutablePredecessors.add(edge)
      }

      // Normal-flow edges from each block's last real instruction.
      for (bi in blocks.indices) {
        val block = blocks[bi]
        val nextBlock = blocks.getOrNull(bi + 1)
        val lastReal = block.last
        when (lastReal) {
          is JumpInsnNode -> {
            val target = blockAtLabel(lastReal.label)
            if (lastReal.opcode == Opcodes.GOTO) {
              if (target != null) addEdge(block, target, EdgeKind.UNCONDITIONAL)
            } else {
              if (target != null) addEdge(block, target, EdgeKind.CONDITIONAL)
              if (nextBlock != null) addEdge(block, nextBlock, EdgeKind.FALL_THROUGH)
            }
          }
          is TableSwitchInsnNode -> {
            lastReal.labels.forEach { l -> blockAtLabel(l)?.let { addEdge(block, it, EdgeKind.SWITCH) } }
            blockAtLabel(lastReal.dflt)?.let { addEdge(block, it, EdgeKind.SWITCH) }
          }
          is LookupSwitchInsnNode -> {
            lastReal.labels.forEach { l -> blockAtLabel(l)?.let { addEdge(block, it, EdgeKind.SWITCH) } }
            blockAtLabel(lastReal.dflt)?.let { addEdge(block, it, EdgeKind.SWITCH) }
          }
          else -> {
            // Real terminal (return/athrow) → no successor; otherwise fall through.
            if (lastReal == null || lastReal.opcode !in BasicBlock.RETURN_OPCODES) {
              if (nextBlock != null) addEdge(block, nextBlock, EdgeKind.FALL_THROUGH)
            }
          }
        }
      }

      // Exception edges: every block overlapping [start, end) reaches each handler entry.
      for (tcb in method.tryCatchBlocks.orEmpty()) {
        val startPos = positionOf[tcb.start] ?: continue
        val endPos = positionOf[tcb.end] ?: continue
        val handlerBlock = blockAtLabel(tcb.handler) ?: continue
        for (bi in blocks.indices) {
          val block = blocks[bi]
          val blockStart = leaderList[bi]
          val blockEnd = if (bi + 1 < leaderList.size) leaderList[bi + 1] else insns.size
          // Overlap of [blockStart, blockEnd) with [startPos, endPos).
          if (blockStart < endPos && startPos < blockEnd) {
            addEdge(block, handlerBlock, EdgeKind.EXCEPTION, tcb.type)
          }
        }
      }

      val entry = blocks.first()
      entry.entryFlag = true

      // Reachability: forward traversal from entry over all successor edges (exceptions included).
      val stack = ArrayDeque<BasicBlock>()
      entry.reachableFlag = true
      stack.addLast(entry)
      while (stack.isNotEmpty()) {
        val b = stack.removeLast()
        for (e in b.mutableSuccessors) {
          if (!e.to.reachableFlag) {
            e.to.reachableFlag = true
            stack.addLast(e.to)
          }
        }
      }

      // A trailing pseudo-only block (e.g. a LabelNode after the final return, emitted with debug
      // info to close local-variable scopes) carries no real instruction and no predecessor edge; it
      // is not genuine dead code, so exclude last == null blocks from the unreachable set.
      val unreachable = blocks.filter { !it.reachableFlag && it.last != null }
      return ControlFlowGraph(blocks, entry, unreachable)
    }
  }
}
