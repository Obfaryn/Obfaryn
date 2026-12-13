package com.peco2282.obfaryn.api.transformer

/** One dispersed piece of a decryption key: the resource [path] to ship and its [bytes]. */
class KeyShard(val path: String, val bytes: ByteArray)

/**
 * Disperses a shipped decryption key across several resource shards so there is no single key
 * resource to lift, and so a provider can bind the reassembled key to runtime context (see
 * `ObfuscationConfig.splitKeyMaterial`). The host exposes one through `AssemblyContext.keyShards`
 * when splitting is enabled; a codec that would otherwise ship `key` at one path instead ships each
 * returned [KeyShard] and reassembles them at runtime (XOR of every shard reproduces `key`).
 *
 * This is the weak-reference base: reassembly is a pure function an analyst can follow by reading
 * every shard. The strength of making a lifted/headless decode fail comes from the provider also
 * binding the reassembled key to a runtime-context term (an init-injected value, the integrity
 * digest, a debugger-detection result) that a decode out of its normal flow does not reproduce. It
 * raises the cost of lifting the key; it is not secrecy by itself.
 */
interface KeyShardWriter {
  /**
   * Splits [key] into at least two shards whose XOR is [key], at distinct resource paths derived
   * from [baseName] (which should be the single path the codec would otherwise have used). Shards
   * all have the same length as [key]. Deterministic for a given host generator so reproducible
   * builds stay reproducible.
   */
  fun disperse(key: ByteArray, baseName: String): List<KeyShard>
}
