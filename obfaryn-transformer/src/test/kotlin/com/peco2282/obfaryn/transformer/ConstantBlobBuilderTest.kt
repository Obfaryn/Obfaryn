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
