package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.context.ResourceEntry
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.TransformerReport
import com.peco2282.obfaryn.runtime.ConstantStore
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Type
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.SimpleRemapper
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode

/**
 * Global pass that materializes the externalized constant store built by [StringEncryptionTransformer]
 * and [NumberObfuscationTransformer] in external-storage mode: it writes the accumulated values as one
 * archive resource and injects the dependency-free Java 8 [ConstantStore] reader class, exactly as the
 * prelink runtime is embedded.
 *
 * It runs [after][Transformer.after] those passes with no isolated body feature, so — unlike a
 * budgeted body pass, whose sandbox forbids resource mutation — it may add the resource. It runs after
 * renaming (order 44 > 40), so the injected reader keeps its fixed name and the call sites emitted by
 * string encryption resolve to it unchanged. Does nothing when the store is empty.
 *
 * ## Per-artifact namespacing
 *
 * [namespace] is `null` for a single-artifact run and for the first store-externalizing artifact of a
 * cross-artifact assembly: the reader keeps its canonical name and the store its canonical
 * [ConstantStore.RESOURCE] path, so output is byte-identical to a build without assembly. For every
 * further artifact the assembly passes a distinct token, and this pass materializes an independent
 * store: the resource moves to a per-artifact path, the injected reader is renamed to a per-artifact
 * class, its own [ConstantStore.RESOURCE] constant is rewritten to the new path, and this artifact's
 * call sites that referenced the canonical reader are repointed at the renamed one. That makes several
 * independently externalized archives coexist on one class loader without the first archive's store
 * shadowing the rest (see [ConstantStore]).
 *
 * @since 1.16.1
 */
class ConstantStoreMaterializer @JvmOverloads constructor(
  private val store: ConstantBlobBuilder,
  // @JvmOverloads keeps the original single-argument constructor in the bytecode, so adding this
  // per-artifact namespace does not break the frozen obfaryn-transformer provider ABI. The two-argument
  // (namespace) form is @since 1.17.0; the single-argument form is @since 1.16.1.
  private val namespace: String? = null,
) : Transformer {
  override val id = StandardPassIds.CONSTANT_STORE
  override val order = 44
  override val after = setOf(StandardPassIds.STRING_ENCRYPTION, StandardPassIds.NUMBER_OBFUSCATION)

  /** Canonical reader name and resource path; the namespaced variants derive from these. */
  private val canonicalReader = Type.getInternalName(ConstantStore::class.java)
  private val canonicalAbsPath = ConstantStore.RESOURCE

  /** This artifact's reader internal name: canonical unless a namespace token was supplied. */
  private val readerName = namespace?.let { "${canonicalReader}_$it" } ?: canonicalReader
  /** This artifact's store resource path (absolute, as the reader reads it; archive-relative to write it). */
  private val absPath = namespace?.let { "/META-INF/obfaryn/c$it" } ?: canonicalAbsPath
  private val resourcePath = absPath.removePrefix("/")

  private var bytes = 0
  private var readerInjected = false

  override fun transform(context: ObfuscationContext) {
    bytes = 0
    readerInjected = false
    if (store.isEmpty()) return
    val data = store.toByteArray()
    require(!context.hasResource(resourcePath)) { "Constant store resource collision: $resourcePath" }
    context.putResource(ResourceEntry(resourcePath, data))
    bytes = data.size
    readerInjected = injectReader(context)
    // A namespaced reader has a new name, so this artifact's call sites (emitted against the canonical
    // reader before renaming, and left untouched by the global rename because the reader is injected
    // afterwards) must be repointed at it. The canonical case keeps the name and needs no rewrite.
    if (readerName != canonicalReader) repointCallSites(context)
  }

  override fun report() = TransformerReport(
    id,
    mapOf(
      "constantStoreBytes" to bytes.toLong(),
      "constantStoreReaderInjected" to if (readerInjected) 1L else 0L,
    ),
  )

  private fun injectReader(context: ObfuscationContext): Boolean {
    val reader = readerNode()
    val existing = context.findClass(readerName)
    if (existing != null) {
      require(normalized(existing).contentEquals(normalized(reader))) {
        "Constant store reader class collision: $readerName"
      }
      return false
    }
    require(!context.hasResource("$readerName.class")) {
      "Constant store reader resource collision: $readerName"
    }
    context.putClass(reader)
    return true
  }

  /**
   * The reader as a [ClassNode]: the embedded [ConstantStore] bytes, renamed to [readerName] and with
   * its [ConstantStore.RESOURCE] constant rewritten to [absPath] when namespaced. The canonical case
   * returns the bytes unchanged, so a non-assembly build is byte-identical.
   */
  private fun readerNode(): ClassNode {
    val node = ClassNode()
    val source = ConstantStore::class.java.getResourceAsStream("/$canonicalReader.class")!!.use { it.readBytes() }
    val visitor = if (readerName == canonicalReader) node
    else ClassRemapper(node, SimpleRemapper(canonicalReader, readerName))
    ClassReader(source).accept(visitor, ClassReader.SKIP_DEBUG)
    if (absPath != canonicalAbsPath) rewriteResourceConstant(node)
    return node
  }

  /**
   * Rewrites the reader's `RESOURCE` path from [canonicalAbsPath] to [absPath]: the field's constant
   * value and the inlined `LDC` the compiler emits for it at every use (the lookup in `load`).
   */
  private fun rewriteResourceConstant(node: ClassNode) {
    node.fields.firstOrNull { it.name == "RESOURCE" && it.value == canonicalAbsPath }?.value = absPath
    for (method in node.methods) for (insn in method.instructions) {
      if (insn is LdcInsnNode && insn.cst == canonicalAbsPath) insn.cst = absPath
    }
  }

  /** Repoints `INVOKESTATIC`s against the canonical reader onto this artifact's renamed reader. */
  private fun repointCallSites(context: ObfuscationContext) {
    for (node in context.classes.values) {
      if (node.name == readerName) continue
      for (method in node.methods) for (insn in method.instructions) {
        if (insn is MethodInsnNode && insn.owner == canonicalReader) insn.owner = readerName
      }
    }
  }

  /** Signature-stripped, re-serialized bytes for an order-independent collision comparison. */
  private fun normalized(node: ClassNode): ByteArray {
    val raw = ClassWriter(0).also { node.accept(it) }.toByteArray()
    val normalized = ClassNode()
    ClassReader(raw).accept(normalized, ClassReader.SKIP_DEBUG)
    normalized.signature = null
    normalized.fields.forEach { it.signature = null }
    normalized.methods.forEach { it.signature = null }
    return ClassWriter(0).also { normalized.accept(it) }.toByteArray()
  }
}
