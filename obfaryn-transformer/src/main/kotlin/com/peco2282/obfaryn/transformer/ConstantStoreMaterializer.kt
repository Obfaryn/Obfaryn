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
import org.objectweb.asm.tree.ClassNode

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
 */
class ConstantStoreMaterializer(private val store: ConstantBlobBuilder) : Transformer {
  override val id = StandardPassIds.CONSTANT_STORE
  override val order = 44
  override val after = setOf(StandardPassIds.STRING_ENCRYPTION, StandardPassIds.NUMBER_OBFUSCATION)

  private var bytes = 0
  private var readerInjected = false

  override fun transform(context: ObfuscationContext) {
    bytes = 0
    readerInjected = false
    if (store.isEmpty()) return
    val data = store.toByteArray()
    val path = ConstantStore.RESOURCE.removePrefix("/")
    require(!context.hasResource(path)) { "Constant store resource collision: $path" }
    context.putResource(ResourceEntry(path, data))
    bytes = data.size
    readerInjected = injectReader(context)
  }

  override fun report() = TransformerReport(
    id,
    mapOf(
      "constantStoreBytes" to bytes.toLong(),
      "constantStoreReaderInjected" to if (readerInjected) 1L else 0L,
    ),
  )

  private fun injectReader(context: ObfuscationContext): Boolean {
    val reader = ClassNode()
    ConstantStore::class.java.getResourceAsStream("/$READER_NAME.class")!!.use {
      ClassReader(it).accept(reader, ClassReader.SKIP_DEBUG)
    }
    val existing = context.findClass(READER_NAME)
    if (existing != null) {
      require(normalized(existing).contentEquals(normalized(reader))) {
        "Constant store reader class collision: $READER_NAME"
      }
      return false
    }
    require(!context.hasResource("$READER_NAME.class")) {
      "Constant store reader resource collision: $READER_NAME"
    }
    context.putClass(reader)
    return true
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

  private companion object {
    val READER_NAME: String = Type.getInternalName(ConstantStore::class.java)
  }
}
