package com.peco2282.obfaryn.core.transformer

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.TransformerReport
import java.nio.file.Path
import java.util.Random

/**
 * OSS-1: virtualizes the injected runtime decoder itself, so the plain, reversible decode routine is
 * no longer present in the shipped bytecode — a tool that recovers values by lifting or emulating the
 * shipped decoder meets a virtual program instead. With the built-in open-source codec this alone does
 * not defeat static recovery (the decode algorithm is public and the per-site key material stays at the
 * call sites); its protective value is realized with a non-public codec and key/tweak hiding.
 *
 * [targets] is the shared registry the decoder-injecting passes populate during their own
 * `transform()` with each decoder's original `owner.name(descriptor)` identity (v1: the per-class
 * string decryptor). This pass runs after those passes inject the decoders but before renaming, so
 * the registered identities still match. It selects exactly those identities (as literal full-match
 * patterns) and virtualizes them with [VirtualizationSelectionMode.ELIGIBLE], so a decoder that
 * cannot be encoded keeps its original bytecode rather than failing the run. Each decoder already has
 * a per-site cache, so the interpreter runs only on the first use of each site; steady-state is
 * unchanged. An empty registry is a no-op (byte-identical to builds that leave the feature off).
 */
class DecoderVirtualizationTransformer(
  private val targets: Set<String>,
  private val random: Random,
  private val runtimeGroupSize: Int = 8,
  private val classpath: List<Path> = emptyList(),
) : Transformer {
  override val id = StandardPassIds.DECODER_VIRTUALIZATION
  // After string encryption (20) injects the decryptor and before renaming (40) rewrites its owner;
  // see [targets]. Later than the user-facing virtualization pass (5), which cannot see the decoder.
  override val order = 21
  override val requiresFrameRecomputation = true

  private var inner: VirtualizationTransformer? = null
  override val transformedCount: Int get() = inner?.transformedCount ?: 0

  override fun transform(context: ObfuscationContext) {
    if (targets.isEmpty()) return
    val selectors = targets.sorted().map(Regex::escape)
    VirtualizationTransformer(selectors, random, runtimeGroupSize,
      VirtualizationSelectionMode.ELIGIBLE, classpath).also { inner = it; it.transform(context) }
  }

  override fun report(): TransformerReport = inner?.report() ?: TransformerReport(id)
}
