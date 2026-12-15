/**
 * Prelink linkage generation.
 *
 * <p>{@code PrelinkGenerator} and {@code PrelinkRuntimeTransformer} emit explicit, site-count-bounded
 * caller-side linkage: prelink can initialize the caller but does not execute targets, and is bounded
 * by site count rather than elapsed time.
 */
package com.peco2282.obfaryn.transformer.linkage;
