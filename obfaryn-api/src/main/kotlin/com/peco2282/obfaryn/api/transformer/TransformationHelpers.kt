package com.peco2282.obfaryn.api.transformer

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.protection.BodyFeature
import com.peco2282.obfaryn.bytecode.uniqueMethodName as bcUniqueMethodName
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode

/**
 * Visits a snapshot of classes and methods allowed by the host's body policy.
 * Newly added methods are not visited. This checks permission, not bytecode eligibility;
 * callers must still check constructors, abstract/native methods and supported instructions.
 */
fun ObfuscationContext.forEachTransformableMethod(action: (ClassNode, MethodNode) -> Unit) {
  val methods = classes.values.toList().flatMap { owner -> owner.methods.toList().map { owner to it } }
  for ((owner, method) in methods) {
    if (transformationPolicy.canTransformBody(owner, method)) action(owner, method)
  }
}

/**
 * Finds an unused method name, conservatively avoiding every existing overload.
 *
 * Moved to the standard-free `obfaryn-bytecode` module. This forwarder is kept for source
 * compatibility and delegates to [com.peco2282.obfaryn.bytecode.uniqueMethodName].
 */
@Deprecated(
  "Moved to obfaryn-bytecode",
  ReplaceWith("uniqueMethodName(prefix)", "com.peco2282.obfaryn.bytecode.uniqueMethodName"),
)
fun ClassNode.uniqueMethodName(prefix: String): String = bcUniqueMethodName(prefix)

/** Feature-aware variant; legacy policy restrictions always remain in force. */
fun ObfuscationContext.forEachTransformableMethod(
  feature: BodyFeature,
  action: (ClassNode, MethodNode) -> Unit,
) {
  for (owner in classes.values.toList()) for (method in owner.methods.toList()) {
    if (transformationPolicy.canTransformBody(owner, method, feature)) action(owner, method)
  }
}
