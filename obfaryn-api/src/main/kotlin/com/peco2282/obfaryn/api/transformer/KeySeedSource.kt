package com.peco2282.obfaryn.api.transformer

import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode

/**
 * Binds an encryption key path to a whole-program integrity digest, so that a single decryption
 * site cannot be reversed in isolation and the runtime seed term cannot be stripped without
 * corrupting the key.
 *
 * A keyed transformer (such as the standard string encryptor) routes its effective key through one
 * per-build *carrier* class. This source folds a build-time [secret] into the key material stored at
 * each site, and [emitSeedCorrection] appends a runtime term `carrier ^ keySeed()` to the carrier's
 * key computation. The host bakes the carrier constant to `secret ^ D_build` once the build digest
 * `D_build` is known, and a runtime `keySeed()` recomputes the same digest `D_runtime` from the
 * running archive. When untampered, `D_runtime == D_build` and the folded terms cancel, so decoding
 * is byte-for-byte unchanged. When the archive is tampered with, `D_runtime != D_build`, the key is
 * wrong, and the output breaks.
 *
 * The seed term is **load-bearing, not a removable gate**: the stored key is `trueKey ^ secret`, and
 * the carrier holds `secret ^ D_build`, so the only way back to `trueKey` is `^ keySeed()` with the
 * correct digest. Deleting the `^ keySeed()` term (or the carrier constant) yields `trueKey ^ D_build`,
 * i.e. a wrong key — unlike a check that an attacker can simply NOP out.
 *
 * This raises the cost of local, single-site reversal (it now requires faithfully recomputing the
 * whole-archive digest); it does **not** make reversal impossible and makes no secrecy guarantee.
 *
 * The [secret] is known before the digest is computed, so the constants a transformer stores at each
 * site stay digest-independent — avoiding the chicken-and-egg where the digest would depend on
 * constants that depend on the digest. Only the carrier class (excluded from `D_build`) carries a
 * digest-dependent constant, baked after the fact.
 */
interface KeySeedSource {
  /**
   * Per-build secret folded into each stored key constant (`stored = trueKey ^ secret`). Fixed for
   * the whole run and known before the digest, so stored constants do not depend on `D_build`.
   */
  val secret: Int

  /**
   * Appends, to [method] of its owning [carrier] class, the bytecode that turns the effective key
   * already on the stack into `effectiveKey ^ carrierConstant ^ keySeed()`, and records the carrier
   * constant site so the host can bake it to `secret ^ D_build`. Registers [carrier] as a
   * digest-excluded seed holder. Emits no return; the caller owns stack-map/return and must ensure
   * `maxStack` accounts for two extra ints.
   */
  fun emitSeedCorrection(carrier: ClassNode, method: MethodNode)
}
