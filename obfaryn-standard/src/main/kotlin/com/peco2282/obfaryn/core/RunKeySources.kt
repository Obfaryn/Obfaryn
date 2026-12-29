package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.KeyChainMixer
import com.peco2282.obfaryn.api.transformer.KeyShardWriter
import com.peco2282.obfaryn.core.chain.RandomKeyShardWriter
import com.peco2282.obfaryn.core.chain.SyntheticKeyChainMixer
import com.peco2282.obfaryn.core.integrity.IntegrityKeyBindingSource
import java.util.Random

/**
 * The key services one artifact's passes share through `AssemblyContext`, allocated identically by the
 * single-artifact and the assembly paths so no key option is honored by one and ignored by the other.
 */
internal class RunKeySources private constructor(
  val keySeed: IntegrityKeyBindingSource?,
  val keyChain: KeyChainMixer?,
  val keyShards: KeyShardWriter?,
) {
  companion object {
    fun allocate(config: ObfuscationConfig, context: ObfuscationContext, random: Random): RunKeySources {
      // Integrity key binding (KEY mode): allocate the runtime helper name and per-build secret up
      // front so keyed passes (standard and extension) can reference the same source through the
      // assembly context. Requires integrity keys; bypassed under dry-run. OFF/DETECT allocate nothing.
      val keySeed = if (config.integrityKeyBinding == IntegrityKeyBinding.KEY && !config.dryRun) {
        requireNotNull(config.integrityPrivateKey) {
          "integrityKeyBinding=KEY requires integrity keys (integrityPrivateKey/integrityPublicKey)"
        }
        var helperName: String
        do { helperName = "obfaryn/integrity/V" + java.lang.Long.toUnsignedString(random.nextLong(), 36) }
        while (context.hasClass(helperName) || context.hasResource("$helperName.class"))
        IntegrityKeyBindingSource(random.nextInt(), helperName)
      } else null
      // Execution-order key chaining: a weak, constant-based mixer for LINEAR; DOMINATOR is not built
      // yet. OFF allocates nothing and leaves output byte-identical. Independent of dry-run (pure
      // bytecode, no archive dependency).
      val keyChain = when (config.chainedKeys) {
        ChainedKeys.OFF -> null
        ChainedKeys.LINEAR -> SyntheticKeyChainMixer()
        ChainedKeys.DOMINATOR -> error("chainedKeys=DOMINATOR is not yet implemented; use LINEAR")
      }
      // Key-material splitting: a weak XOR-shard writer a provider codec can use to disperse its
      // shipped key resource and bind the reassembled key to runtime context. Disabled leaves output
      // byte-identical (the standard pipeline ships no key resource; nothing calls it). Shares the
      // assembly generator; it consumes nothing until a codec calls disperse().
      return RunKeySources(keySeed, keyChain, if (config.splitKeyMaterial) RandomKeyShardWriter(random) else null)
    }
  }
}
