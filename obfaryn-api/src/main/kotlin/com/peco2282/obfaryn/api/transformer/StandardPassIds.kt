package com.peco2282.obfaryn.api.transformer

/**
 * The well-known [Transformer.id]s of the standard recipe's passes — the public vocabulary that
 * forms their ordering/dependency contract.
 *
 * These IDs are referenced by string from several modules (a pass's [Transformer.after] /
 * [Transformer.requires], the standard Obfuscator's report lookups, the transformer builder's
 * duplicate-registration guards) and by external recipes and platform providers that order their
 * own passes relative to the standard pipeline (for example `after = setOf(StandardPassIds.RENAME)`).
 * A raw string literal in any of those places is a silent mis-ordering waiting for a typo; naming
 * the contract here gives one source of truth that a reference can be checked against.
 *
 * Only IDs that are part of this cross-module contract belong here. Passes private to one module,
 * tests, examples, user-supplied custom passes and dynamically generated IDs keep their own local
 * identifiers and are intentionally absent.
 */
object StandardPassIds {
  /** Class/member/package renaming. Most body passes run [Transformer.after] this. */
  const val RENAME = "rename"

  /** Control-flow flattening/dispatch. */
  const val CONTROL_FLOW = "control-flow"

  /** Method-body virtualization. */
  const val VIRTUALIZATION = "virtualization"

  /** Virtualization of the injected runtime decoders themselves (OSS-1). */
  const val DECODER_VIRTUALIZATION = "decoder-virtualization"

  /** String-literal encryption. */
  const val STRING_ENCRYPTION = "string-encryption"

  /**
   * Materialization of the externalized constant store (string encryption's resource-backed storage
   * mode): writes the payload resource and injects its reader. [Transformer.after] [STRING_ENCRYPTION].
   */
  const val CONSTANT_STORE = "constant-store"

  /** Integer/number-literal obfuscation. */
  const val NUMBER_OBFUSCATION = "number-obfuscation"

  /** Integer arithmetic obfuscation. */
  const val INTEGER_ARITHMETIC = "integer-arithmetic"

  /** Constant-field inlining/obfuscation. */
  const val CONSTANT_FIELDS = "constant-fields"

  /** Call-site indirection. [PRELINK_RUNTIME] requires it. */
  const val CALL_INDIRECTION = "call-indirection"

  /** Optional prelink API injection; [Transformer.requires] [CALL_INDIRECTION]. */
  const val PRELINK_RUNTIME = "prelink-runtime"

  /** Kotlin data-class `toString()` label stripping from eligible string-concatenation recipes. */
  const val DATA_CLASS_TOSTRING = "data-class-tostring"

  /** Debug-info, Kotlin-metadata, generic-signature and parameter-name stripping. */
  const val METADATA_STRIP = "metadata-strip"

  /** Stripping of parameter/property names from Kotlin null-check messages. */
  const val NULL_CHECK_MESSAGES = "null-check-message-strip"

  /** Declaration of the original default `serialVersionUID` on serializable classes that keep their name. */
  const val SERIAL_VERSION = "serial-version"

  /**
   * Every standard pass ID above. A [Transformer] whose [Transformer.id] is absent from this set is
   * a non-standard pass — supplied by an external recipe, a platform provider or a custom pass — so
   * this is the one place to tell "the standard recipe" apart from extensions by id.
   */
  val all: Set<String> = setOf(
    RENAME, CONTROL_FLOW, VIRTUALIZATION, DECODER_VIRTUALIZATION, STRING_ENCRYPTION, CONSTANT_STORE,
    NUMBER_OBFUSCATION, INTEGER_ARITHMETIC, CONSTANT_FIELDS, CALL_INDIRECTION, PRELINK_RUNTIME,
    DATA_CLASS_TOSTRING, METADATA_STRIP, NULL_CHECK_MESSAGES, SERIAL_VERSION,
  )
}
