package com.peco2282.obfaryn.live;

/** A string literal and integer arithmetic for the string/number passes to rewrite. */
final class Secrets {
  private Secrets() {}
  static String secret() { return "plain-text-literal-12345"; }
  static int arithmetic(int a, int b) { return a * b + 1337; }
}
