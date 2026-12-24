package com.peco2282.obfaryn.api.transformer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier

class StandardPassIdsTest {

  /**
   * [StandardPassIds.all] documents itself as containing every standard pass ID declared in the
   * object, and is the one place that tells standard passes from external ones. A constant that is
   * declared but missing from the set (as `DECODER_VIRTUALIZATION` once was) silently misclassifies
   * its pass as an extension, so pin the set to the declared constants.
   */
  @Test fun allContainsEveryDeclaredPassId() {
    val declared = StandardPassIds::class.java.declaredFields
      .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
      .onEach { it.isAccessible = true }
      .map { it.get(null) as String }
      .toSet()
    assertEquals(declared, StandardPassIds.all,
      "StandardPassIds.all must contain exactly the declared pass-id constants")
  }
}
