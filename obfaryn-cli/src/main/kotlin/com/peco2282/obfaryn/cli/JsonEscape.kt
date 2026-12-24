package com.peco2282.obfaryn.cli

/**
 * Escapes [s] for embedding as a JSON string body (the text BETWEEN the surrounding quotes), per
 * RFC 8259: the backslash and double-quote, and every control character below U+0020 — the short
 * escapes where JSON defines them (`\b \t \n \f \r`) and `\u00XX` for the rest. The hand-rolled JSON
 * writers in this module only escaped `\` and `"`, so a transform reason, class name or report value
 * containing a newline, tab or other control character produced output that is not valid JSON.
 */
internal fun jsonEscape(s: String): String {
  val sb = StringBuilder(s.length + 8)
  for (c in s) {
    when (c) {
      '\\' -> sb.append("\\\\")
      '"' -> sb.append("\\\"")
      '\b' -> sb.append("\\b")
      '\u000C' -> sb.append("\\f")
      '\n' -> sb.append("\\n")
      '\r' -> sb.append("\\r")
      '\t' -> sb.append("\\t")
      else -> if (c < '\u0020') sb.append("\\u%04x".format(c.code)) else sb.append(c)
    }
  }
  return sb.toString()
}
