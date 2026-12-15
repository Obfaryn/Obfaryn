/**
 * Optional standard transformation passes layered on the Obfaryn API.
 *
 * <p>Includes string encryption, number obfuscation, control-flow transformation, call
 * indirection, constant-field extraction, metadata stripping and null-check message rewriting.
 * These are standard implementations of the {@code obfaryn-api} contracts; the core engine does
 * not depend on this module, and hosts or external recipes opt into the passes they want.
 */
package com.peco2282.obfaryn.transformer;
