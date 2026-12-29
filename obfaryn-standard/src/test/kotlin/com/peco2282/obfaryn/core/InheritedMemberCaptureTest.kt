package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.fixtures.DifferentialRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * javac names the subclass as the owner of an inherited member reference (`Sub.a`). A generated name
 * given to one of the subclass's own members must therefore never equal an inherited one: the JVM would
 * resolve the reference to the new member, silently changing the program.
 */
class InheritedMemberCaptureTest {
  @TempDir lateinit var dir: Path
  private val config = ObfuscationConfig(applicationPackages = listOf("app"), seed = 42,
    stringEncryption = false, numberObfuscation = false, keep = listOf("app.Main"), verifyOutput = true)

  @Test fun renamedFieldDoesNotCaptureAnInheritedField() {
    assertEquals("5100", DifferentialRun.java(dir, config, mapOf(
      "app/Main" to "package app; public class Main { public static String run() { return \"\" + new Sub().f(); } }",
      "app/Color" to "package app; public class Color { protected int a = 5; }",
      "app/Middle" to "package app; public class Middle extends Color { private int own = 9; int own() { return own; } }",
      "app/Sub" to """package app; public class Sub extends Middle {
        private int foo = 100; int f() { return a * 1000 + foo; } }""",
    )))
  }

  @Test fun renamedFieldOfAnIntermediateClassDoesNotCaptureEither() {
    // Only Leaf refers to `a`; the reference passes through Middle, whose private field is renamed.
    assertEquals("5009", DifferentialRun.java(dir, config, mapOf(
      "app/Main" to "package app; public class Main { public static String run() { return \"\" + new Leaf().f(); } }",
      "app/Color" to "package app; public class Color { protected int a = 5; }",
      "app/Middle" to "package app; public class Middle extends Color { private int own = 9; int own() { return own; } }",
      "app/Leaf" to "package app; public class Leaf extends Middle { int f() { return a * 1000 + own(); } }",
    )))
  }

  @Test fun renamedFieldDoesNotCaptureAFieldInheritedFromALibrary() {
    val library = DifferentialRun.compile(dir.resolve("library"), mapOf(
      "lib/Base" to "package lib; public class Base { protected int a = 7; }"))
    assertEquals("71", DifferentialRun.java(dir, config.copy(classpath = listOf(library)), mapOf(
      "app/Main" to "package app; public class Main { public static String run() { return \"\" + new Sub().f(); } }",
      "app/Sub" to """package app; public class Sub extends lib.Base {
        private int foo = 1; int f() { return a * 10 + foo; } }""",
    )))
  }

  @Test fun renamedPrivateAndStaticMethodsDoNotCaptureInheritedMethods() {
    assertEquals("605115", DifferentialRun.java(dir, config.copy(keep = listOf("app.Main", "app.Color")), mapOf(
      "app/Main" to "package app; public class Main { public static String run() { return \"\" + new Sub().f(); } }",
      "app/Color" to """package app; public class Color {
        public int a() { return 5; } public static int b() { return 6; } }""",
      "app/Sub" to """package app; public class Sub extends Color {
        private int foo() { return 100; } private static int bar() { return 7; } private static int baz() { return 8; }
        int f() { return a() * 1000 + foo() + b() * 100000 + bar() + baz(); } }""",
    )))
  }

  @Test fun methodInheritedFromALibraryAndReachedByAMethodReferenceIsNotCaptured() {
    val library = DifferentialRun.compile(dir.resolve("library"), mapOf(
      "lib/Base" to "package lib; public class Base { public int a() { return 5; } }"))
    assertEquals("105", DifferentialRun.java(dir, config.copy(classpath = listOf(library)), mapOf(
      "app/Main" to "package app; public class Main { public static String run() { return \"\" + new Sub().f(); } }",
      "app/Sub" to """package app; public class Sub extends lib.Base {
        private int foo() { return 100; }
        int f() { java.util.function.IntSupplier s = this::a; return s.getAsInt() + foo(); } }""",
    )))
  }
}
