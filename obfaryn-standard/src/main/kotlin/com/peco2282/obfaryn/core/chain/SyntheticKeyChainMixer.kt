package com.peco2282.obfaryn.core.chain

import com.peco2282.obfaryn.api.transformer.KeyChainMixer
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.VarInsnNode

/**
 * The OSS weak-reference [KeyChainMixer]: a `long` accumulator seeded from a per-run build constant
 * and advanced by a fixed 64-bit mix of a per-site build constant, ignoring the decoded value. Its
 * value at every site is therefore a compile-time constant an analyst can fold away — it is the
 * execution-order *plumbing*, not a resistance claim. It breaks the naive lift (copying a decode
 * site's stored key and calling the decoder standalone recovers a corrupted key), which is the OSS
 * half of the chained-keys gate. A paid-tier mixer folds the decoded plaintext into the accumulator
 * so a later site's key cannot be recovered without actually decoding the earlier ones in order.
 */
class SyntheticKeyChainMixer : KeyChainMixer {
  private fun seed(runSalt: Int): Long = (runSalt.toLong() and 0xffffffffL) or (runSalt.toLong() shl 32)

  override fun emitSeed(code: InsnList, accLocal: Int, runSalt: Int) {
    code.add(LdcInsnNode(seed(runSalt)))
    code.add(VarInsnNode(Opcodes.LSTORE, accLocal))
  }

  override fun emitAdvance(code: InsnList, accLocal: Int, siteSalt: Int, decodedLocal: Int) {
    // acc = (acc ^ siteSalt) * PRIME. Decoded value deliberately unused: the weak base is constant.
    code.add(VarInsnNode(Opcodes.LLOAD, accLocal))
    code.add(LdcInsnNode(siteSalt.toLong()))
    code.add(InsnNode(Opcodes.LXOR))
    code.add(LdcInsnNode(PRIME))
    code.add(InsnNode(Opcodes.LMUL))
    code.add(VarInsnNode(Opcodes.LSTORE, accLocal))
  }

  override fun accumulatorAt(runSalt: Int, siteSalts: IntArray, priorPlaintexts: List<String>, index: Int): Int {
    var acc = seed(runSalt)
    for (j in 0 until index) acc = (acc xor siteSalts[j].toLong()) * PRIME
    return acc.toInt()
  }

  private companion object {
    // 64-bit FNV prime; odd, so the mix is invertible and never collapses a nonzero accumulator to 0.
    const val PRIME = 0x100000001B3L
  }
}
