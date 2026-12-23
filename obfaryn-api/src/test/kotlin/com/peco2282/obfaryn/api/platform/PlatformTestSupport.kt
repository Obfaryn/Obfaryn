package com.peco2282.obfaryn.api.platform

import com.peco2282.obfaryn.api.PlatformContext
import com.peco2282.obfaryn.api.context.ResourceEntry
import org.objectweb.asm.tree.ClassNode

/** Minimal [PlatformContext] over a fixed class map, shared by the platform-helper tests. */
internal class FakePlatformContext(override val classes: Map<String, ClassNode>) : PlatformContext {
  override val resources: Map<String, ResourceEntry> = emptyMap()
}
