package com.peco2282.obfaryn.core.integrity

import com.peco2282.obfaryn.api.transformer.KeySeedSource
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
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
 * per-build key-mixer carrier. Later passes replace class nodes, and renaming also changes their names,
 * so the host calls [rebind] once names are final and before the exclusion list is read. After the
 * sealed archive's digest is known, [bake] adds `secret ^ D_build` to every carrier; the matching runtime
 * `keySeed()` recovers it only when the archive is intact. [carrierClassNodes] are re-serialized by the
 * host because they change after the output is first written, and [carrierClasses] / this helper are
 * excluded from the digest.
 *
 * @property secret per-build secret folded into stored key material.
 * @property helperName internal name of the injected integrity runtime helper exposing `keySeed()I`.
 */
class IntegrityKeyBindingSource(
  override val secret: Int,
  val helperName: String,
) : KeySeedSource {
  private val carriers = linkedMapOf<String, ClassNode>()
  private val archived = mutableSetOf<String>()

  /** Internal names of the carrier classes registered so far; excluded from the build digest. */
  val carrierClasses: Set<String> get() = carriers.keys

  /** Carrier class nodes to re-serialize after [bake], keyed by internal name. */
  val carrierClassNodes: Collection<ClassNode> get() = carriers.values

  override fun emitSeedCorrection(carrier: ClassNode, method: MethodNode) {
    carriers[carrier.name] = carrier
    // Turns the effective key already on the stack into `effectiveKey ^ keySeed()`, where keySeed()
    // returns D_runtime. [bake] completes it with `^ (secret ^ D_build)` next to the same call, so no
    // pass in between can rewrite the constant or lose it. Removing either term leaves a wrong key
    // (`trueKey ^ D_build` or `trueKey ^ secret ^ D_runtime`), so neither can be NOPed away.
    method.instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, helperName, SEED_METHOD, SEED_DESCRIPTOR, false))
    method.instructions.add(InsnNode(Opcodes.IXOR))
  }

  /**
   * Follows the registered carriers to the nodes that are written. A renaming pass puts a remapped copy
   * of every class in place of the original, usually under another name; a carrier still registered under
   * its old identity would be digested instead of excluded, and its constant would be baked into a node
   * that is never written. [originalName] maps the current name of a class in [classes] to its name
   * before renaming. Any other class that calls this source's `keySeed()` becomes a carrier too. A
   * carrier that is not in the archive yet (an extension may inject one later) stays registered as is.
   */
  fun rebind(classes: Collection<ClassNode>, originalName: (String) -> String) {
    val current = classes.associateBy { originalName(it.name) }
    val nodes = carriers.map { (name, node) -> current[name] ?: node } +
      classes.filter { node -> node.methods.any { method -> method.instructions.any(::isSeedCall) } }
    carriers.clear()
    nodes.associateByTo(carriers) { it.name }
    classes.mapTo(hashSetOf()) { it.name }.filterTo(archived) { it in carriers }
  }

  /** Entry names the runtime digest must skip: this helper and every carrier class. */
  fun excludedEntryNames(): List<String> =
    (listOf(helperName) + carriers.keys).map { "$it.class" }

  /** Entry names of the carriers [rebind] found in the archive; each must still be there to be baked. */
  fun archivedEntryNames(): List<String> = archived.map { "$it.class" }

  /**
   * Adds the `secret ^ dBuild` constant beside every carrier's seed call. Call once, after the digest
   * is known.
   *
   * @throws IllegalStateException if a carrier no longer contains the seed call. Its archive could only
   *   decode garbage, so the build fails instead.
   */
  fun bake(dBuild: Int) {
    for (carrier in carriers.values) {
      val calls = carrier.methods.flatMap { method -> method.instructions.filter(::isSeedCall).map { method to it } }
      check(calls.isNotEmpty()) { "Integrity key binding: carrier ${carrier.name} no longer calls its key seed" }
      for ((method, call) in calls) {
        method.instructions.insertBefore(call, LdcInsnNode(secret xor dBuild))
        method.instructions.insert(call, InsnNode(Opcodes.IXOR))
      }
    }
  }

  private fun isSeedCall(instruction: AbstractInsnNode): Boolean =
    instruction is MethodInsnNode && instruction.opcode == Opcodes.INVOKESTATIC &&
      instruction.owner == helperName && instruction.name == SEED_METHOD && instruction.desc == SEED_DESCRIPTOR

  private companion object {
    const val SEED_METHOD = "keySeed"
    const val SEED_DESCRIPTOR = "()I"
  }
}
