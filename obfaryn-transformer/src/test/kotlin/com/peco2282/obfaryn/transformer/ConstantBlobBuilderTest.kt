package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.runtime.ConstantStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Random

class ConstantBlobBuilderTest {

  @Test
  fun roundTripsEveryCodeUnitThroughTheRuntimeReader() {
    val builder = ConstantBlobBuilder()
    val values = listOf(
      "",
      "a",
      "hello world",
      "ünïcödé",
      "日本語",
      "😀",              // a well-formed surrogate pair
      "\uD800",                    // a lone high surrogate
      "\uDFFF",                    // a lone low surrogate
      "tail\u0000null",            // embedded NUL
    )
    val offsets = values.map(builder::add)
    val store = builder.toByteArray()
    for (index in values.indices) {
      assertEquals(
        values[index],
        ConstantStore.decode(store, offsets[index], values[index].length),
        "round-trip failed at index $index",
      )
    }
  }

  @Test
  fun roundTripsNumericConstantsIncludingEdgeBitPatterns() {
    val builder = ConstantBlobBuilder()
    val ints = listOf(0, 1, -1, Int.MIN_VALUE, Int.MAX_VALUE, 1234567)
    val longs = listOf(0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 9_000_000_000L)
    val floats = listOf(0.0f, -0.0f, 1.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.MIN_VALUE)
    val doubles = listOf(0.0, -0.0, 3.14159, Double.NaN, Double.NEGATIVE_INFINITY, Double.MAX_VALUE)
    val io = ints.map(builder::addInt)
    val lo = longs.map(builder::addLong)
    val fo = floats.map(builder::addFloat)
    val dobj = doubles.map(builder::addDouble)
    val store = builder.toByteArray()
    ints.forEachIndexed { i, v -> assertEquals(v, ConstantStore.readInt(store, io[i])) }
    longs.forEachIndexed { i, v -> assertEquals(v, ConstantStore.readLong(store, lo[i])) }
    // Compare raw bits so -0.0 and the exact NaN pattern must survive, not just numeric equality.
    floats.forEachIndexed { i, v -> assertEquals(v.toRawBits(), ConstantStore.readInt(store, fo[i])) }
    doubles.forEachIndexed { i, v -> assertEquals(v.toRawBits(), ConstantStore.readLong(store, dobj[i])) }
  }

  @Test
  fun storesIdenticalPayloadsOnce() {
    val builder = ConstantBlobBuilder()
    val first = builder.add("repeated")
    val sizeAfterFirst = builder.size
    val second = builder.add("repeated")
    assertEquals(first, second, "the same payload must reuse its offset")
    assertEquals(sizeAfterFirst, builder.size, "the same payload must not grow the store")
  }

  @Test
  fun fuzzRoundTripsRandomStrings() {
    val random = Random(20261217L)
    val builder = ConstantBlobBuilder()
    val values = (0 until 500).map { randomString(random) }
    val offsets = values.map(builder::add)
    val store = builder.toByteArray()
    for (index in values.indices) {
      assertEquals(
        values[index],
        ConstantStore.decode(store, offsets[index], values[index].length),
        "fuzz round-trip failed at index $index",
      )
    }
  }

  private fun randomString(random: Random): String {
    val length = random.nextInt(40)
    return buildString { repeat(length) { append(random.nextInt(0x10000).toChar()) } }
  }
}
