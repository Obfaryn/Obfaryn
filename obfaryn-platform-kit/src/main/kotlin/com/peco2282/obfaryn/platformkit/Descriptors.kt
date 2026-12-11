/*
 * Platform-kit · names and descriptors.
 *
 * The one place to turn a reflected `Class`/`Method`/`Field`/`Constructor`, or a class name held as
 * a string, into the JVM internal name, descriptor or `MemberKey` that the other kit helpers and the
 * keep API expect. Prefer the reflection-based forms when the type is on the classpath; use the
 * string helpers (`toInternalName`, `objectDescriptorOf`) for a framework the provider deliberately
 * does not depend on. Routing every conversion through here avoids hand-written `replace('.', '/')`
 * or `"L" + name + ";"` passing one name form where another is expected.
 */
package com.peco2282.obfaryn.platformkit

import com.peco2282.obfaryn.api.transformer.MemberKey
import com.peco2282.obfaryn.bytecode.objectDescriptorOf as bcObjectDescriptorOf
import com.peco2282.obfaryn.bytecode.toInternalName as bcToInternalName
import com.peco2282.obfaryn.bytecode.descriptor as bcDescriptor
import com.peco2282.obfaryn.bytecode.internalName as bcInternalName
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * JVM type descriptor for this class (e.g. `Ljava/lang/String;`, `I`, `[Ljava/lang/Object;`),
 * computed from the real `Class` object instead of hand-written. Only usable when the class is
 * actually loadable on the current classpath — a target framework's type that a platform
 * provider deliberately does not depend on (to avoid pulling in that framework's jar) still needs
 * the string-based [isAnnotatedWith] and [isSubtypeOf] overloads instead.
 */
@Deprecated("Use obfaryn-bytecode", replaceWith = ReplaceWith("com.peco2282.obfaryn.bytecode.descriptor"))
val Class<*>.descriptor: String get() = bcDescriptor

/** JVM internal name for this class (e.g. `java/lang/String`), computed instead of hand-written. */
@Deprecated("Use obfaryn-bytecode", replaceWith = ReplaceWith("com.peco2282.obfaryn.bytecode.internalName"))
val Class<*>.internalName: String get() = bcInternalName

/**
 * JVM method descriptor matching this reflected method's actual parameter and return types
 * (e.g. `(Ljava/lang/String;I)V`), instead of hand-written.
 */
@Deprecated("Use obfaryn-bytecode", replaceWith = ReplaceWith("com.peco2282.obfaryn.bytecode.descriptor"))
val Method.descriptor: String get() = bcDescriptor

/** JVM method descriptor matching this reflected constructor's actual parameter types. */
@Deprecated("Use obfaryn-bytecode", replaceWith = ReplaceWith("com.peco2282.obfaryn.bytecode.descriptor"))
val Constructor<*>.descriptor: String get() = bcDescriptor

/**
 * This method's identity as a [MemberKey] (owner, name, descriptor), instead of writing all three
 * by hand. Only usable when the declaring class is actually on the current classpath; see
 * [isAnnotatedWith] and [isSubtypeOf] for matching a target framework's own methods by name alone.
 */
val Method.memberKey: MemberKey get() = MemberKey(declaringClass.bcInternalName, name, bcDescriptor)

/** This constructor's identity as a [MemberKey], using the JVM's own name (`<init>`) for it. */
val Constructor<*>.memberKey: MemberKey get() = MemberKey(declaringClass.bcInternalName, "<init>", bcDescriptor)

/** This field's identity as a [MemberKey] (owner, name, its type's descriptor). */
val Field.memberKey: MemberKey get() = MemberKey(declaringClass.bcInternalName, name, type.bcDescriptor)

// --- String-level JVM name/descriptor conversions ---
// The one authoritative place for converting between the three easily-confused class-name forms:
// dotted (`com.example.Foo`), JVM internal (`com/example/Foo`) and object descriptor
// (`Lcom/example/Foo;`). Do not hand-write `replace('.', '/')` or `"L" + name + ";"` elsewhere;
// route it through these so a provider never passes one form where another is expected. For a type
// that is actually loadable, prefer the reflection-based [internalName]/[descriptor] above.

/**
 * Converts a dotted class name (`java.lang.Runnable`) to JVM internal form (`java/lang/Runnable`).
 * An internal name passes through unchanged. Do not pass a descriptor (`Ljava/lang/Runnable;`) here.
 */
@Deprecated("Use obfaryn-bytecode", replaceWith = ReplaceWith("com.peco2282.obfaryn.bytecode.internalName"))
fun String.toInternalName(): String = bcToInternalName()

/**
 * JVM object type descriptor (`Lcom/example/Foo;`) for a class named in dotted or internal form.
 * For a reflected [Class], prefer [descriptor]; use this only for a name held as a plain string.
 */
@Deprecated("Use obfaryn-bytecode", replaceWith = ReplaceWith("com.peco2282.obfaryn.bytecode.objectDescriptorOf"))
fun objectDescriptorOf(className: String): String = bcObjectDescriptorOf(className)
