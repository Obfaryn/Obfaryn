package com.peco2282.obfaryn.transformer

import java.io.ByteArrayOutputStream

/**
 * Accumulates string payloads for the externalized constant store, the resource-backed storage mode
 * of [StringEncryptionTransformer]. Each payload is appended as fixed-width big-endian UTF-16, so
 * every [Char] (lone surrogates included) round-trips exactly through
 * [com.peco2282.obfaryn.runtime.ConstantStore.decode].
 *
 * [add] returns the byte offset of a payload's first code unit; the matching use site passes that
 * offset and the payload's `length` (code-unit count) to the runtime reader. Identical payloads are
 * stored once, so repeated ciphertext does not grow the store.
 *
 * Append-only and deterministic: an offset handed out stays valid even though the store resource is
 * written later by a separate global pass. A budget-rejected class may leave its payloads unreferenced
 * in the store (dead bytes), which is harmless; strict dead-byte elimination is a later refinement.
 */
class ConstantBlobBuilder {
  private val bytes = ByteArrayOutputStream()
  private val interned = HashMap<String, Int>()

  /** Appends [value] if not already stored and returns the byte offset of its first UTF-16 code unit. */
  fun add(value: String): Int = interned.getOrPut(value) {
    val offset = bytes.size()
    for (character in value) {
      val code = character.code
      bytes.write((code ushr 8) and 0xFF)
      bytes.write(code and 0xFF)
    }
    offset
  }

  /** Current store size in bytes. */
  val size: Int get() = bytes.size()

  /** True until the first payload is added. */
  fun isEmpty(): Boolean = bytes.size() == 0

  /** Snapshot of the accumulated store. */
  fun toByteArray(): ByteArray = bytes.toByteArray()
}
