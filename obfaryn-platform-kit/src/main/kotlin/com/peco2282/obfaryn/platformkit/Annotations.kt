/*
 * Platform-kit · annotation detection (deprecated forwarders).
 *
 * `isAnnotatedWith` moved to `obfaryn-bytecode`; the declarations here are thin, deprecated
 * forwarders kept for source compatibility. New code should import
 * `com.peco2282.obfaryn.bytecode.isAnnotatedWith` directly.
 */
package com.peco2282.obfaryn.platformkit

import com.peco2282.obfaryn.bytecode.isAnnotatedWith as bcIsAnnotatedWith
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldNode
import org.objectweb.asm.tree.MethodNode

/** @see com.peco2282.obfaryn.bytecode.isAnnotatedWith */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isAnnotatedWith(annotationClassName)"))
fun MethodNode.isAnnotatedWith(annotationClassName: String): Boolean = bcIsAnnotatedWith(annotationClassName)

/** @see com.peco2282.obfaryn.bytecode.isAnnotatedWith */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isAnnotatedWith(annotationClassName)"))
fun ClassNode.isAnnotatedWith(annotationClassName: String): Boolean = bcIsAnnotatedWith(annotationClassName)

/** @see com.peco2282.obfaryn.bytecode.isAnnotatedWith */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isAnnotatedWith(annotationClassName)"))
fun FieldNode.isAnnotatedWith(annotationClassName: String): Boolean = bcIsAnnotatedWith(annotationClassName)

/** @see com.peco2282.obfaryn.bytecode.isAnnotatedWith */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isAnnotatedWith(annotationClass)"))
fun MethodNode.isAnnotatedWith(annotationClass: Class<out Annotation>): Boolean = bcIsAnnotatedWith(annotationClass)

/** @see com.peco2282.obfaryn.bytecode.isAnnotatedWith */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isAnnotatedWith(annotationClass)"))
fun ClassNode.isAnnotatedWith(annotationClass: Class<out Annotation>): Boolean = bcIsAnnotatedWith(annotationClass)

/** @see com.peco2282.obfaryn.bytecode.isAnnotatedWith */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isAnnotatedWith(annotationClass)"))
fun FieldNode.isAnnotatedWith(annotationClass: Class<out Annotation>): Boolean = bcIsAnnotatedWith(annotationClass)

/** @see com.peco2282.obfaryn.bytecode.isAnnotatedWith */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isAnnotatedWith<T>()"))
inline fun <reified T : Annotation> MethodNode.isAnnotatedWith(): Boolean = bcIsAnnotatedWith(T::class.java)

/** @see com.peco2282.obfaryn.bytecode.isAnnotatedWith */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isAnnotatedWith<T>()"))
inline fun <reified T : Annotation> ClassNode.isAnnotatedWith(): Boolean = bcIsAnnotatedWith(T::class.java)

/** @see com.peco2282.obfaryn.bytecode.isAnnotatedWith */
@Deprecated("Moved to obfaryn-bytecode", ReplaceWith("com.peco2282.obfaryn.bytecode.isAnnotatedWith<T>()"))
inline fun <reified T : Annotation> FieldNode.isAnnotatedWith(): Boolean = bcIsAnnotatedWith(T::class.java)
