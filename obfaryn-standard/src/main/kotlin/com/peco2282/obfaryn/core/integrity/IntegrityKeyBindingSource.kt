package com.peco2282.obfaryn.core.integrity

import com.peco2282.obfaryn.api.transformer.KeySeedSource
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode

/**
 * Build-side [KeySeedSource] that binds the standard string-encryption key path to the integrity
 * digest `D_build` (see [KeySeedSource] for the scheme and its limits).
 *
 * The transformer folds [secret] into each stored key constant and calls [emitSeedCorrection] on the
 * per-build key-mixer carrier. After the sealed archive's digest is known, [bake] writes
 * `secret ^ D_build` into every recorded carrier constant; the matching runtime `keySeed()` recovers
 * it only when the archive is intact. [carrierClassNodes] are re-serialized by the host because they
 * change after the output is first written, and [carrierClasses] / this helper are excluded from the
 * digest.
 *
 * @property secret per-build secret folded into stored key material.
 * @property helperName internal name of the injected integrity runtime helper exposing `keySeed()I`.
 */
class IntegrityKeyBindingSource(
  override val secret: Int,
  val helperName: String,
) : KeySeedSource {
  private val placeholders = mutableListOf<LdcInsnNode>()
  private val carriers = linkedMapOf<String, ClassNode>()

  /** Internal names of the carrier classes registered so far; excluded from the build digest. */
  val carrierClasses: Set<String> get() = carriers.keys

  /** Carrier class nodes to re-serialize after [bake], keyed by internal name. */
  val carrierClassNodes: Collection<ClassNode> get() = carriers.values

  override fun emitSeedCorrection(carrier: ClassNode, method: MethodNode) {
    carriers[carrier.name] = carrier
    val placeholder = LdcInsnNode(0)
    placeholders += placeholder
    // Turns the effective key already on the stack into `effectiveKey ^ carrierConstant ^ keySeed()`.
    // carrierConstant is baked to `secret ^ D_build`; keySeed() returns D_runtime. Removing either
    // term leaves `trueKey ^ D_build`, i.e. a wrong key, so the term cannot be NOPed away.
    method.instructions.add(placeholder)
    method.instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, helperName, "keySeed", "()I", false))
    method.instructions.add(InsnNode(Opcodes.IXOR))
    method.instructions.add(InsnNode(Opcodes.IXOR))
  }

  /** Entry names the runtime digest must skip: this helper and every carrier class. */
  fun excludedEntryNames(): List<String> =
    (listOf(helperName) + carriers.keys).map { "$it.class" }

  /** Bakes `secret ^ dBuild` into every carrier constant. Call once, after the digest is known. */
  fun bake(dBuild: Int) {
    val baked = secret xor dBuild
    placeholders.forEach { it.cst = baked }
  }
}
