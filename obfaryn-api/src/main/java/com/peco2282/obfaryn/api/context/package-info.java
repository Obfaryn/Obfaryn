/**
 * Transformation-context value types.
 *
 * <p>{@code ResourceEntry} pairs a resource name with its binary data, with content-based
 * equality over both. The byte array is retained and exposed without copying, so it must not be
 * mutated while the entry is used as a hash-based collection key.
 */
package com.peco2282.obfaryn.api.context;
