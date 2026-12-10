package com.peco2282.obfaryn.core.rename

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NameGeneratorTest {
  @Test
  fun `generated class names never collide with Windows device names`() {
    // aux/con/nul/prn fall inside the three-letter range; a `.class` so named cannot be extracted
    // or loaded from an exploded directory on Windows, so the generator must skip them.
    val windowsReserved = setOf("con", "prn", "aux", "nul")
    val generator = SequentialNameGenerator()
    val produced = HashSet<String>()
    repeat(20000) { produced += generator.next() }
    for (name in windowsReserved) assertTrue(name !in produced) { "generator produced reserved name $name" }
    // sanity: three-letter names are actually reached in this sample.
    assertTrue(produced.any { it.length == 3 }) { "sample did not reach three-letter names" }
  }
}
