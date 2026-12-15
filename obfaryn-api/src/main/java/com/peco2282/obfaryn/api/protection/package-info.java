/**
 * Protection-policy contracts: body-feature selection and per-method control-flow protection.
 *
 * <p>{@code BodyFeature} names independent body passes (strings, numbers, control flow, calls,
 * integer arithmetic, constant fields); enabling one never selects interpreter conversion.
 * Selection is always annotation- or explicit-pattern-driven: it is never inferred from a
 * method's name (such as {@code tick}/{@code onTick}) and is never expanded through a protection
 * profile on its own.
 */
package com.peco2282.obfaryn.api.protection;
