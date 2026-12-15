/**
 * The Obfaryn extension entry point: the platform and host-integration contracts an external
 * recipe implements.
 *
 * <p>Implement {@code PlatformProvider}/{@code Platform} to detect platform-specific inputs,
 * discover entrypoints and contribute keep rules, annotation policies and generated
 * classes/resources/archives. {@code PlatformConfiguration}, {@code PlatformContext},
 * {@code PlatformExtension}, {@code PlatformValues} and {@code ObfuscationContext} carry the
 * host state a platform reads and the configuration it returns.
 */
package com.peco2282.obfaryn.api;
