/**
 * A read-only control-flow-graph model for a single method.
 *
 * <p>{@code ControlFlowGraph} builds the basic-block/edge structure of one {@code MethodNode}
 * ({@code BasicBlock}, {@code ControlFlowEdge}, {@code EdgeKind}: fall-through, (un)conditional
 * jumps, {@code tableswitch}/{@code lookupswitch}, exception-handler edges, explicit unreachable
 * blocks) without modifying the method. It is a generation-side structural tool carrying no
 * obfuscation policy; {@code jsr}/{@code ret} methods are refused ({@code ofOrNull} returns
 * {@code null}, {@code of} throws) rather than mismodelled.
 */
package com.peco2282.obfaryn.api.cfg;
