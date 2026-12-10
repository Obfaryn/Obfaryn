package com.peco2282.obfaryn.core.rename

interface NameGenerator { fun next(): String }

class SequentialNameGenerator : NameGenerator {
  private var index = 0
  // Language keywords plus Windows reserved device names: a `.class` file named con/prn/aux/nul/
  // com1-9/lpt1-9 cannot be extracted or loaded from an exploded directory on Windows. Generated
  // names are lowercase, so the lowercase forms suffice.
  private val reserved = setOf(
    "do", "if", "in", "int", "new", "try", "for", "var", "val", "fun", "is", "as",
    "con", "prn", "aux", "nul",
    "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
    "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
  )
  override fun next(): String {
    while (true) {
      var n = index++
      val result = StringBuilder()
      do {
        result.append(('a'.code + n % 26).toChar())
        n = n / 26 - 1
      } while (n >= 0)
      val candidate = result.reverse().toString()
      if (candidate !in reserved) return candidate
    }
  }
}
