package com.peco2282.obfaryn.standard

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.PlatformOptions
import com.peco2282.obfaryn.api.assembly.AssemblyContext
import com.peco2282.obfaryn.api.assembly.OutputProcessor
import com.peco2282.obfaryn.api.assembly.TransformationPackage
import com.peco2282.obfaryn.api.assembly.TransformationPackageProvider
import com.peco2282.obfaryn.api.transformer.StandardPassIds
import com.peco2282.obfaryn.api.transformer.Transformer
import com.peco2282.obfaryn.api.transformer.TransformerRegistry
import com.peco2282.obfaryn.api.protection.BodyFeature
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.InsnNode
import java.nio.file.Path

/**
 * Test-only recipe selected by id `test-recorder`. By default it registers no transformer and records that
 * [AssemblyContext.outputProcessor]'s `afterWrite` is invoked by the assembly, and optionally calls
 * [AssemblyContext.protectInput] so a test can assert the overwrite guard fires. It verifies that a
 * provider-supplied package reaches a cross-artifact assembly (`--package`/`--no-default-package`
 * equivalents) and that output-processor wiring matches single-artifact runs.
 */
object RecordingPackageState {
  val afterWrites = mutableListOf<Path>()

  /** When non-null, the package calls `protectInput` with this path during configure. */
  var protectInputPath: Path? = null

  /** When true, `afterWrite` throws after recording, to exercise output rollback. */
  var failAfterWrite = false

  /** Class names each hook saw, keyed by hook: `pass` (declared after the rename) and `beforeWrite`. */
  val seenClasses = mutableMapOf<String, Set<String>>()

  /** When true, the package registers a pass that declares itself after the rename. */
  var registerPostRenamePass = false

  /** When positive, the package registers a body pass before and one after the rename, each adding this many instructions. */
  var growBy = 0

  fun reset() {
    growBy = 0
    seenClasses.clear()
    registerPostRenamePass = false
    afterWrites.clear()
    failAfterWrite = false
    protectInputPath = null
  }
}

private class GrowingPass(override val id: String, override val after: Set<String>) : Transformer {
  override val order = 0
  override val isolatedBodyFeature = BodyFeature("test:$id")
  override var transformedCount = 0
    private set

  override fun transform(context: ObfuscationContext) {
    transformedCount = 0
    for (owner in context.classes.values) for (method in owner.methods) {
      if (method.name.startsWith("<")) continue
      repeat(RecordingPackageState.growBy) { method.instructions.insert(InsnNode(Opcodes.NOP)) }
      transformedCount++
    }
  }
}

class RecordingPackage : TransformationPackage {
  override fun configure(context: AssemblyContext, registry: TransformerRegistry) {
    RecordingPackageState.protectInputPath?.let(context::protectInput)
    if (RecordingPackageState.registerPostRenamePass) registry.add(object : Transformer {
      override val id = "test-after-rename"
      override val order = 0
      override val after = setOf(StandardPassIds.RENAME)
      override fun transform(context: ObfuscationContext) {
        RecordingPackageState.seenClasses["pass"] = context.classes.keys.toSet()
      }
    })
    if (RecordingPackageState.growBy > 0) {
      registry.add(GrowingPass("test-grow-before", emptySet()))
      registry.add(GrowingPass("test-grow-after", setOf(StandardPassIds.RENAME)))
    }
    context.outputProcessor(object : OutputProcessor {
      override fun beforeWrite(context: ObfuscationContext) {
        RecordingPackageState.seenClasses["beforeWrite"] = context.classes.keys.toSet()
      }
      override fun afterWrite(output: Path) {
        RecordingPackageState.afterWrites.add(output)
        check(!RecordingPackageState.failAfterWrite) { "injected afterWrite failure" }
      }
    })
  }
}

class RecordingPackageProvider : TransformationPackageProvider {
  override val id = "test-recorder"
  override fun create(options: PlatformOptions): TransformationPackage = RecordingPackage()
}
