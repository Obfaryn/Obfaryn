package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.runtime.ConstantStore
import org.objectweb.asm.Type
import java.io.ByteArrayOutputStream

/**
 * Accumulates constants for the externalized constant store, the resource-backed storage mode of
 * [StringEncryptionTransformer] and [NumberObfuscationTransformer]. Strings are appended as
 * fixed-width big-endian UTF-16, so every [Char] (lone surrogates included) round-trips exactly
 * through [ConstantStore.decode]; `int`/`float` occupy 4 big-endian bytes and `long`/`double` 8,
 * matching [ConstantStore.intAt]/[ConstantStore.longAt]/[ConstantStore.floatAt]/[ConstantStore.doubleAt].
 *
 * Each `add*` returns the byte offset of the stored value; the matching use site passes that offset
 * (and, for strings, the code-unit `length`) to the runtime reader. Identical values of the same kind
 * are stored once, so repeated payloads do not grow the store.
 *
 * Append-only and deterministic: an offset handed out stays valid even though the store resource is
 * written later by a separate global pass. A budget-rejected class may leave its values unreferenced
 * in the store (dead bytes), which is harmless; strict dead-byte elimination is a later refinement.
 *
 * @since 1.16.1
 */
class ConstantBlobBuilder {
  private val bytes = ByteArrayOutputStream()
  // Keyed by the typed value: a String and a boxed Int/Long/Float/Double never compare equal across
  // kinds, so one map safely deduplicates every kind without an offset being reused at a wrong width.
  private val interned = HashMap<Any, Int>()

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

  /** Appends [value] (4 big-endian bytes) if new and returns its byte offset. */
  fun addInt(value: Int): Int = interned.getOrPut(value) { bytes.size().also { writeInt(value) } }

  /** Appends [value] (8 big-endian bytes) if new and returns its byte offset. */
  fun addLong(value: Long): Int = interned.getOrPut(value) { bytes.size().also { writeLong(value) } }

  /** Appends [value] (raw 4-byte big-endian bits) if new and returns its byte offset. */
  fun addFloat(value: Float): Int =
    interned.getOrPut(value) { bytes.size().also { writeInt(value.toRawBits()) } }

  /** Appends [value] (raw 8-byte big-endian bits) if new and returns its byte offset. */
  fun addDouble(value: Double): Int =
    interned.getOrPut(value) { bytes.size().also { writeLong(value.toRawBits()) } }

  private fun writeInt(value: Int) {
    bytes.write((value ushr 24) and 0xFF)
    bytes.write((value ushr 16) and 0xFF)
    bytes.write((value ushr 8) and 0xFF)
    bytes.write(value and 0xFF)
  }

  private fun writeLong(value: Long) {
    for (shift in 56 downTo 0 step 8) bytes.write(((value ushr shift) and 0xFF).toInt())
  }

  /** Current store size in bytes. */
  val size: Int get() = bytes.size()

  /** True until the first value is added. */
  fun isEmpty(): Boolean = bytes.size() == 0

  /** Snapshot of the accumulated store. */
  fun toByteArray(): ByteArray = bytes.toByteArray()

  companion object {
    /** Internal name of the injected reader every stored value is read back through. */
    val READER: String = Type.getInternalName(ConstantStore::class.java)
  }
}
