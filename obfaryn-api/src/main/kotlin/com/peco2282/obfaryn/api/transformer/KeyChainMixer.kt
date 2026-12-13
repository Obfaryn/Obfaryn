package com.peco2282.obfaryn.api.transformer

import org.objectweb.asm.tree.InsnList

/**
 * Chains string-decryption keys to execution order (see `ObfuscationConfig.ChainedKeys`), so that a
 * decode lifted out of its normal flow — a single site copied into a scratch program, or the decoder
 * invoked headlessly — recovers the wrong key.
 *
 * The string pass threads a hidden, method-local `long` **accumulator** through each maximal
 * straight-line run of at least two decode sites in a method. For such a run it:
 *
 *  1. calls [emitSeed] once, before the run's first site, to compute the run's initial accumulator
 *     and store it into the method-local `accLocal`;
 *  2. at each site, folds the build-time accumulator value from [accumulatorAt] into the key constant
 *     it stores, and emits code that reads the live accumulator back out and XORs it into the key
 *     again — so an in-order run cancels the two and recovers the true key, while a site reached with
 *     the wrong accumulator (standalone, or out of order) gets a corrupted key;
 *  3. after each site, once the decoded `String` has been stored into the method-local
 *     `decodedLocal`, calls [emitAdvance] to advance the accumulator for the next site.
 *
 * The contract is: the runtime value produced by [emitSeed] followed by one [emitAdvance] per
 * preceding site, taken as an `int`, must equal [accumulatorAt] for the same index on an in-order
 * execution. The accumulator is also the load-bearing key term — the stored key is wrong without it,
 * so it cannot simply be NOPed out (the same posture as [KeySeedSource]).
 *
 * The OSS implementation mixes only per-build salts, so its accumulator is a compile-time constant an
 * analyst can fold away; it is the weak-reference base. A paid-tier implementation also folds the
 * just-decoded plaintext (available at [emitAdvance] in `decodedLocal`, and passed to [accumulatorAt]
 * as `priorPlaintexts`) into the accumulator, so recovering a later site's key requires actually
 * decoding the earlier ones in order rather than constant-folding. This raises the cost of lifting a
 * single decode; it is not secrecy and does not survive whole-program normalization.
 */
interface KeyChainMixer {
  /**
   * Appends, to [code], the bytecode that computes a straight-line run's initial accumulator and
   * stores it as a `long` into local slot [accLocal]. [runSalt] is a per-run build constant. Leaves
   * the operand stack as it found it.
   */
  fun emitSeed(code: InsnList, accLocal: Int, runSalt: Int)

  /**
   * Appends, to [code], the bytecode that advances the accumulator in local [accLocal] after one
   * site, using the per-site build constant [siteSalt]. The just-decoded `String` for that site is in
   * local [decodedLocal]; the weak base ignores it, a strong provider folds it in. Operates only on
   * [accLocal] and [decodedLocal] and leaves the operand stack as it found it, so it may run with the
   * decoded value already on the stack below.
   */
  fun emitAdvance(code: InsnList, accLocal: Int, siteSalt: Int, decodedLocal: Int)

  /**
   * The build-time accumulator value, as an `int`, in effect for the site at [index] in a run (0 =
   * the run's first site): the result of [emitSeed] with [runSalt] followed by [emitAdvance] for each
   * earlier site with that site's salt from [siteSalts] and its plaintext from [priorPlaintexts]
   * (`priorPlaintexts[j]` is the literal decoded at site `j`, for `j < index`). The transformer folds
   * this into the key it stores at the site.
   */
  fun accumulatorAt(runSalt: Int, siteSalts: IntArray, priorPlaintexts: List<String>, index: Int): Int
}
