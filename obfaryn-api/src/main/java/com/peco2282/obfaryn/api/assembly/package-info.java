/**
 * Public assembly contracts shared by Obfaryn's own passes and external recipes.
 *
 * <p>A {@code TransformationPackage} is a reusable recipe that registers its passes against a
 * {@code TransformerRegistry} inside {@code configure}, constructing stateful passes once per run
 * and caching no state across runs. {@code AssemblyContext} exposes the host services available
 * while assembling a run (the input/output artifact, reproducibility, dependency/key protection,
 * name preservation); {@code AssemblyArtifact} and {@code AssemblyResult} describe the artifact and
 * the outcome. No standard implementation is required to use these contracts.
 */
package com.peco2282.obfaryn.api.assembly;
