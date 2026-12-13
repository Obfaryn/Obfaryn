package com.peco2282.obfaryn.core.chain

import com.peco2282.obfaryn.api.transformer.KeyShard
import com.peco2282.obfaryn.api.transformer.KeyShardWriter
import java.util.Random

/**
 * The OSS [KeyShardWriter]: splits a key into [shardCount] shards whose XOR reproduces the key. The
 * first `shardCount - 1` shards are random (from the host's seeded generator, so reproducible builds
 * stay reproducible) and the last is their XOR with the key. Shard paths sit beside the original
 * under a per-split subdirectory so they do not collide. Reassembly (XOR) is a pure function — this
 * is the weak base; a provider binds the reassembled key to runtime context for the real strength.
 */
class RandomKeyShardWriter(private val random: Random, private val shardCount: Int = 3) : KeyShardWriter {
  init {
    require(shardCount >= 2) { "a key must split into at least two shards, was $shardCount" }
  }

  override fun disperse(key: ByteArray, baseName: String): List<KeyShard> {
    val dir = baseName.substringBeforeLast('/', "")
    val name = baseName.substringAfterLast('/')
    val prefix = if (dir.isEmpty()) "s" else "$dir/s"
    val accumulator = key.copyOf()
    val shards = ArrayList<KeyShard>(shardCount)
    for (index in 0 until shardCount - 1) {
      val bytes = ByteArray(key.size)
      random.nextBytes(bytes)
      for (i in bytes.indices) accumulator[i] = (accumulator[i].toInt() xor bytes[i].toInt()).toByte()
      shards.add(KeyShard("$prefix$index/$name", bytes))
    }
    shards.add(KeyShard("$prefix${shardCount - 1}/$name", accumulator))
    return shards
  }
}
