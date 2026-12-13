package com.peco2282.obfaryn.core.chain

import java.util.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RandomKeyShardWriterTest {
  private fun xorAll(shards: List<ByteArray>): ByteArray {
    val out = ByteArray(shards.first().size)
    for (shard in shards) for (i in out.indices) out[i] = (out[i].toInt() xor shard[i].toInt()).toByte()
    return out
  }

  @Test
  fun xorOfEveryShardReproducesTheKey() {
    val key = ByteArray(16).also { Random(1).nextBytes(it) }
    for (count in 2..6) {
      val shards = RandomKeyShardWriter(Random(42), count).disperse(key, "META-INF/obf/strings/k")
      assertEquals(count, shards.size, "shard count")
      shards.forEach { assertEquals(key.size, it.bytes.size, "shard length") }
      assertEquals(shards.size, shards.map { it.path }.toSet().size, "paths distinct")
      shards.forEach { assertTrue(it.path.endsWith("/k"), "keeps base name: ${it.path}") }
      assertArrayEquals(key, xorAll(shards.map { it.bytes }), "reassembled key ($count shards)")
    }
  }

  @Test
  fun sameGeneratorSeedIsReproducible() {
    val key = ByteArray(24).also { Random(7).nextBytes(it) }
    val a = RandomKeyShardWriter(Random(99)).disperse(key, "k")
    val b = RandomKeyShardWriter(Random(99)).disperse(key, "k")
    assertEquals(a.map { it.path }, b.map { it.path })
    a.zip(b).forEach { (x, y) -> assertArrayEquals(x.bytes, y.bytes) }
  }

  @Test
  fun rejectsFewerThanTwoShards() {
    assertThrows(IllegalArgumentException::class.java) { RandomKeyShardWriter(Random(1), 1) }
  }
}
