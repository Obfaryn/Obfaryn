package com.peco2282.obfaryn.core.jar

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.bytecode.ClassHierarchy
import com.peco2282.obfaryn.core.platformClassLoader
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Path

/**
 * Resolves hierarchy from transformed input, dependency archives/directories and JDK class resources.
 *
 * Thin host adapter over the standard-free [ClassHierarchy] in `obfaryn-bytecode`: it feeds the
 * context's current classes and this module's platform class loader. All resolution logic
 * (`lookup`, `commonSuperClass`, the `Info` view) is inherited.
 *
 * [siblingClasses] adds classes that belong to the same program but not to this archive (the other
 * artifacts of a cross-artifact assembly); the context's own class wins on a name clash.
 */
class ClassHierarchyResolver(
  context: ObfuscationContext, classpath: List<Path>, siblingClasses: Map<String, ClassNode> = emptyMap(),
) : ClassHierarchy(siblingClasses + context.classes, classpath, platformClassLoader())
