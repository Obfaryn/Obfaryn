package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.core.fixtures.DifferentialRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * The keyed dispatcher joins every block, so a local slot javac reuses for unrelated variables is typed
 * there as their common supertype. Loads must recover the type their own block had, or the method is
 * valid for ASM's hierarchy-free verifier but rejected by the JVM.
 */
class DispatchLocalTypesTest {
  @TempDir lateinit var dir: Path
  private val config = ObfuscationConfig(applicationPackages = listOf("app"), seed = 42, keep = listOf("app.Main"),
    controlFlowMode = ControlFlowMode.DISPATCH, verifyOutput = true)

  private fun run(members: String): String {
    val result = DifferentialRun.java(dir, config, mapOf("app/Main" to "package app; public class Main { $members }"))
    val target = DifferentialRun.dispatchedMethods(dir.resolve("output.jar"), "app/Main")
    assertTrue("target" in target, "the method under test must really use the dispatcher")
    return result
  }

  @Test fun slotReusedForUnrelatedReferenceTypes() {
    assertEquals("14", run("""
      static int target(int x) { int r = 0;
        { String s = "a" + x; if (x > 0) r += s.length(); }
        { Integer i = Integer.valueOf(x * 2); if (x > 1) r += i.intValue(); }
        return r; }
      public static String run() { return "" + (target(1) + target(5)); }"""))
  }

  @Test fun slotReusedForArraysAndObjects() {
    assertEquals("0,0,2,p,q,p,", run("""
      static String target(int x) { StringBuilder b = new StringBuilder();
        for (int i = 0; i < x; i++) { int[] q = new int[1]; if (i % 2 == 0) q[0] = i; b.append(q[0]).append(','); }
        for (int j = 0; j < x; j++) { String[] z = {"p", "q"}; if (j < 9) b.append(z[j % 2]).append(','); }
        return b.toString(); }
      public static String run() { return target(3); }"""))
  }

  @Test fun variableAssignedDifferentSubtypesKeepsItsJoinedType() {
    assertEquals("3/5/4", run("""
      static class A { int v() { return 3; } } static class B extends A { int v() { return 5; } }
      static class C extends A { int v() { return 4; } }
      static int target(int x) { A a; if (x == 0) a = new A(); else if (x == 1) a = new B(); else a = new C();
        int r = 0; if (x < 9) r += a.v(); return r; }
      public static String run() { return target(0) + "/" + target(1) + "/" + target(2); }"""))
  }

  @Test fun joinedVariableSharingASlotWithAnotherVariable() {
    assertEquals("6/7/0", run("""
      static class A { int v() { return 3; } } static class B extends A { int v() { return 5; } }
      static class C extends A { int v() { return 4; } }
      static int target(int x) { int r = 0;
        { A a; if (x == 1) a = new B(); else a = new C(); if (x < 9) r += a.v(); }
        { String s = "n" + x; if (x < 9) r += s.length(); } return r; }
      public static String run() { return target(0) + "/" + target(1) + "/" + target(20); }"""))
  }

  @Test fun joinedLibraryTypesFallBackToTheDirectBranchLayout() {
    // The common superclass of the two lists lives outside the archive, so its name is not known here.
    assertEquals("3/3/0", DifferentialRun.java(dir, config, mapOf("app/Main" to """
      package app; public class Main {
      static int target(int x) { int r = 0;
        { java.util.AbstractList<String> a; if (x == 1) a = new java.util.ArrayList<>(); else a = new java.util.Vector<>();
          if (x < 9) { a.add("q"); r += a.size(); } }
        { String s = "n" + x; if (x < 9) r += s.length(); } return r; }
      public static String run() { return target(0) + "/" + target(1) + "/" + target(20); } }""")))
  }

  @Test fun loadThatIsAlwaysNullKeepsVerifying() {
    assertEquals("4", run("""
      static int length(String s) { return s == null ? 1 : s.length(); }
      static int target(int x) { int r = 0;
        { String s = null; if (x > 0) r += length(s); }
        { Integer i = Integer.valueOf(x); if (x > 0) r += i.intValue(); } return r; }
      public static String run() { return "" + target(3); }"""))
  }
}
