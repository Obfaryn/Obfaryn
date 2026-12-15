/**
 * The transformer SPI: the pass contract and the services a host-loaded pass needs.
 *
 * <p>A {@code Transformer} inspects, modifies or rewrites the class nodes and resources in an
 * {@code ObfuscationContext}; body-changing passes must consult its transformation policy before
 * editing a method, and {@code PipelineConfigurer} registers custom passes without depending on
 * the core engine. The package also holds {@code TransformerRegistry}, name mapping and
 * preservation, number/string strategy hooks and the standard pass ids.
 */
package com.peco2282.obfaryn.api.transformer;
