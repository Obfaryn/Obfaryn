package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.mapping.Mapping
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StacktraceDeobfuscationTest {
  private val mapping = Mapping.parse("""
    com/example/Service -> a/b
      com/example/Service.work()V -> a
      com/example/Service.twin()V -> c
      com/example/Service.twin(I)V -> c
      com/example/Service.other()V -> d
      com/example/Service.left()V -> g
      com/example/Service.right(I)V -> g
    com/example/BadInput -> a/e
    com/example/Plain -> f
  """.trimIndent())

  @Test fun framesWithLoaderAndModulePrefixesAreRestored() {
    val trace = "\tat app//a.b.a(Unknown Source)\n\tat java.base/java.lang.Thread.run(Thread.java:1583)\n" +
      "\tat plugin//a.b.d(SourceFile:7) ~[plugin.jar:?]\n"
    assertEquals(
      "\tat app//com.example.Service.work(Unknown Source)\n\tat java.base/java.lang.Thread.run(Thread.java:1583)\n" +
        "\tat plugin//com.example.Service.other(SourceFile:7) ~[plugin.jar:?]\n",
      mapping.deobfuscateStacktrace(trace))
  }

  @Test fun exceptionHeadersAreRestoredIncludingCausedByAndThreadPrefix() {
    val trace = "Exception in thread \"main\" a.e: bad value for a.b\n" +
      "\tat a.b.a(SourceFile:1)\n" +
      "Caused by: a.e\n" +
      "\tSuppressed: f: closed\n" +
      "\t... 3 more\n"
    assertEquals(
      "Exception in thread \"main\" com.example.BadInput: bad value for a.b\n" +
        "\tat com.example.Service.work(SourceFile:1)\n" +
        "Caused by: com.example.BadInput\n" +
        "\tSuppressed: com.example.Plain: closed\n" +
        "\t... 3 more\n",
      mapping.deobfuscateStacktrace(trace))
  }

  @Test fun unknownClassesAmbiguousMethodsAndPlainLogLinesAreLeftAlone() {
    val trace = "java.lang.IllegalStateException: boom\n" +
      "\tat a.b.c(SourceFile:3)\n\tat a.b.g(SourceFile:4)\n" +
      "INFO started a.b\n" +
      "zzz\n"
    // Overloads of one original name resolve (`c`); `g` is two different originals and a frame has no descriptor, so it stays.
    assertEquals(
      "java.lang.IllegalStateException: boom\n\tat com.example.Service.twin(SourceFile:3)\n\tat com.example.Service.g(SourceFile:4)\nINFO started a.b\nzzz\n",
      mapping.deobfuscateStacktrace(trace))
  }

  @Test fun hyphenatedKeptMethodNameDoesNotBlockOwnerDeobfuscation() {
    // A kept Kotlin inline-class method (e.g. `box-impl`) carries a hyphen. The frame owner class
    // must still be restored; a hyphen-less method-name pattern used to fail the whole frame match
    // and leave the obfuscated owner in place.
    assertEquals("\tat com.example.Service.box-impl(SourceFile:5)\n",
      mapping.deobfuscateStacktrace("\tat a.b.box-impl(SourceFile:5)\n"))
  }

  @Test fun windowsLineEndingsSurvive() {
    assertEquals("Caused by: com.example.BadInput\r\n\tat com.example.Service.work(X)\r\n",
      mapping.deobfuscateStacktrace("Caused by: a.e\r\n\tat a.b.a(X)\r\n"))
  }
}
