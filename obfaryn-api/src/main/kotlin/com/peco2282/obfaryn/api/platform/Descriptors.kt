/*
 * Platform authoring · member keys from reflection.
 *
 * Turn a reflected `Method`/`Constructor`/`Field` into the [MemberKey] that the keep API and the
 * other platform helpers expect, instead of hand-writing owner, name and descriptor. Only usable
 * when the declaring class is actually on the current classpath. For string-level JVM name and
 * descriptor conversions, and for a reflected `Class`, use `obfaryn-bytecode` directly.
 */
package com.peco2282.obfaryn.api.platform

import com.peco2282.obfaryn.api.transformer.MemberKey
import com.peco2282.obfaryn.bytecode.descriptor
import com.peco2282.obfaryn.bytecode.internalName
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * This method's identity as a [MemberKey] (owner, name, descriptor), instead of writing all three
 * by hand. Only usable when the declaring class is actually on the current classpath.
 */
val Method.memberKey: MemberKey get() = MemberKey(declaringClass.internalName, name, descriptor)

/** This constructor's identity as a [MemberKey], using the JVM's own name (`<init>`) for it. */
val Constructor<*>.memberKey: MemberKey get() = MemberKey(declaringClass.internalName, "<init>", descriptor)

/** This field's identity as a [MemberKey] (owner, name, its type's descriptor). */
val Field.memberKey: MemberKey get() = MemberKey(declaringClass.internalName, name, type.descriptor)
