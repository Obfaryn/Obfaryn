/**
 * Transformation policy annotations placed on application code to steer obfuscation.
 *
 * <p>{@code NoObfuscation}, {@code HotPath}, {@code KeepName}, {@code RenameOnly},
 * {@code NoVirtualize}, {@code Virtualize} and {@code Protection} express per-element intent such
 * as excluding latency-sensitive paths from body obfuscation, preserving a name, or opting a
 * member into virtualization. They are read by descriptor (via
 * {@code com.peco2282.obfaryn.api.annotation}) and need not be on the runtime classpath.
 */
package com.peco2282.obfaryn.annotations;
