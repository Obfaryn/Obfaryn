/**
 * Host-loadable reader for Obfaryn policy annotations.
 *
 * <p>{@code ObfuscationAnnotationPolicy} interprets the annotations declared in
 * {@code obfaryn-annotations} directly from ASM nodes by descriptor, so neither the annotation
 * classes nor the core engine need be on the runtime classpath. Both runtime-visible and
 * runtime-invisible annotations are recognized; conflict rejection is a separate {@code validate}
 * step. This is the stable contract host-loaded extension recipes resolve annotation-driven
 * selection through.
 */
package com.peco2282.obfaryn.api.annotation;
