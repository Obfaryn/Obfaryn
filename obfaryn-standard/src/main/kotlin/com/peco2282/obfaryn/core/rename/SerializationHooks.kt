package com.peco2282.obfaryn.core.rename

import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.MethodNode

/**
 * Methods `java.io` serialization finds reflectively by exact name and signature. When one is renamed
 * nothing fails: the default form is used instead, so custom state is lost and singletons multiply.
 *
 * The signature alone decides. A class is often serializable only through a superclass or a library
 * type that may not be resolvable, and an unrelated method of this exact shape is not worth that risk.
 */
internal object SerializationHooks {
  private const val DESERIALIZE_LAMBDA = "\$deserializeLambda\$"
  private val instanceHooks = setOf(
    "writeObject" to "(Ljava/io/ObjectOutputStream;)V",
    "readObject" to "(Ljava/io/ObjectInputStream;)V",
    "readObjectNoData" to "()V",
    "writeReplace" to "()Ljava/lang/Object;",
    "readResolve" to "()Ljava/lang/Object;",
  )

  fun isHook(method: MethodNode): Boolean =
    if (method.access and Opcodes.ACC_STATIC == 0) (method.name to method.desc) in instanceHooks
    else method.name == DESERIALIZE_LAMBDA && method.desc == "(Ljava/lang/invoke/SerializedLambda;)Ljava/lang/Object;"
}
