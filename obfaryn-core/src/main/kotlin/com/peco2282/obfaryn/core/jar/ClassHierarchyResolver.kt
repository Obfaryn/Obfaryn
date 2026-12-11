package com.peco2282.obfaryn.core.jar

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.bytecode.ClassHierarchy
import com.peco2282.obfaryn.core.platformClassLoader
import java.nio.file.Path

/**
 * Resolves hierarchy from transformed input, dependency archives/directories and JDK class resources.
 *
 * Thin host adapter over the standard-free [ClassHierarchy] in `obfaryn-bytecode`: it feeds the
 * context's current classes and this module's platform class loader. All resolution logic
 * (`lookup`, `commonSuperClass`, the `Info` view) is inherited.
 */
class ClassHierarchyResolver(context: ObfuscationContext, classpath: List<Path>) :
  ClassHierarchy(context.classes, classpath, platformClassLoader())
