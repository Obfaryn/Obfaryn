package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.core.fixtures.DifferentialRun
import com.peco2282.obfaryn.core.transformer.VirtualizationSelectionMode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Java 21 class files (pattern switches, sealed types, records, nestmates, indy string concatenation)
 * through renaming, dispatch control flow, call indirection, virtualization and external literals.
 * The other Java differential fixtures compile for Java 8 and cannot contain these shapes.
 */
class ModernJavaDifferentialTest {
  @TempDir lateinit var dir: Path

  private val base = ObfuscationConfig(applicationPackages = listOf("app"),
    keep = listOf("app.Main#run()Ljava/lang/String;"), excludeRenaming = listOf("app/Main"), verifyOutput = true)
  private val configurations = mapOf(
    "rename" to base.copy(stringEncryption = false, numberObfuscation = false),
    "dispatch" to base.copy(protectionLevel = ProtectionLevel.STRONG, controlFlowMode = ControlFlowMode.DISPATCH,
      callIndirection = true, prelinkCalls = true, integerArithmetic = true, chainedKeys = ChainedKeys.LINEAR,
      stripGenericSignatures = true),
    "virtualized" to base.copy(virtualizeMethods = listOf("app/.*"), virtualizeDecoders = true,
      virtualizationSelectionMode = VirtualizationSelectionMode.ELIGIBLE, virtualizeFollowLambdas = true),
    "external" to base.copy(externalizeStrings = true, externalizeNumbers = true, diversifyStringCodecs = true,
      controlFlowMode = ControlFlowMode.LIGHT, flattenPackages = true, targetPackage = "hidden"),
  )

  private fun check(source: String) {
    for ((name, config) in configurations) for (seed in 1L..2L) {
      val directory = Files.createDirectories(dir.resolve("$name-$seed"))
      DifferentialRun.java(directory, config.copy(seed = seed),
        mapOf("app/Main" to "package app;\n$source"), release = 21)
    }
  }

  @Test fun patternSwitchesOverSealedRecordsAndEnums() = check("""
    import java.util.*; public class Main { sealed interface S permits C, R, E {}
    record C(double r) implements S {}
    record R(int w, int h) implements S {}
    enum E implements S { X, Y { int v() { return 9; } }; int v() { return 1; } }
    static String f(Object o) { return switch (o) { case C(double r) when r > 2 -> "big" + r; case C c -> "c" + c;
      case R(int w, int h) -> "r" + w * h; case E.X -> "ex"; case E e -> "e" + e.v() + e;
      case String s when s.isEmpty() -> "empty"; case String s -> s.toUpperCase(); case int[] a -> "ia" + a.length;
      case null -> "null"; default -> o.toString(); }; }
    public static String run() { StringBuilder b = new StringBuilder(); for (Object o : new Object[]{new C(1),
      new C(3), new R(2, 4), E.X, E.Y, "", "qq", new int[3], null, 5L}) b.append(f(o)).append(';');
      return b.toString(); } }
  """.trimIndent())

  @Test fun nestmatesInnerClassesAndPrivateInterfaceMethods() = check("""
    import java.util.*;
    import java.util.function.*; public class Main { private int v = 3;
    private int priv(int x) { return x * v; }
    private static String sp(String s) { return s + s; }
    class In { private int q = priv(2);
    private int get() { return q + v; } }
    interface P { private int h() { return 4; } default int g() { return h() + k(); }
    private static int k() { return 1; } }
    static class G<T extends Comparable<T>> { T best(List<? extends T> l) { T m = null;
      for (T t : l) if (m == null || t.compareTo(m) > 0) m = t; return m; } }
    static abstract class Sh { abstract Object area(); }
    static class Sq extends Sh { Integer area() { return 16; } }
    public static String run() { Main m = new Main(); In i = m.new In(); Function<String,String> f = Main::sp;
      IntUnaryOperator u = m::priv; return i.get() + i.q + f.apply("z") + u.applyAsInt(7) + new P(){}.g() +
      new G<Integer>().best(List.of(3, 9, 4)) + ((Sh) new Sq()).area(); } }
  """.trimIndent())

  @Test fun annotationsProxiesStringSwitchesAndNumerics() = check("""
    import java.util.*;
    import java.util.stream.*;
    import java.lang.annotation.*;
    import java.lang.reflect.*; public class Main {
    @Retention(RetentionPolicy.RUNTIME) @interface An { String value() default "dv";
      Class<?> c() default Main.class; Lv lv() default Lv.HI; int[] n() default {1, 2}; }
    enum Lv { LO, HI }
    @An("w") static class T1 {}
    interface Greeter { String hi(String n); }
    static int sw(String s) { switch (s) { case "Aa": return 1; case "BB": return 2; case "zz": return 3;
      default: return -1; } }
    static long mix(long a, int b, double c, float f, byte y, short z, char ch) { return a * b + (long) (c * f) +
      y - z + ch; }
    static synchronized int tr(int x) { try { if (x > 2) throw new IllegalStateException("q" + x); return x; }
      catch (IllegalStateException | NullPointerException e) { return e.getMessage().length(); } finally { x += 5; } }
    public static String run() throws Exception { An a = T1.class.getAnnotation(An.class);
      Greeter g = (Greeter) Proxy.newProxyInstance(Main.class.getClassLoader(), new Class<?>[]{Greeter.class}, (p,
      m, args) -> "px" + args[0]);
    Map<Lv, Integer> em = new EnumMap<>(Lv.class); for (Lv l : Lv.values()) em.merge(l, 1, Integer::sum);
    String gs = Stream.of("a", "bb", "ccc").collect(Collectors.groupingBy(String::length, TreeMap::new,
      Collectors.joining())).toString();
    int lbl = 0; outer: for (int i = 0; i < 5; i++) for (int j = 0; j < 5; j++) { if (j == 3) continue outer;
      if (i == 3) break outer; lbl += i * j; }
    return a.value() + a.lv() + a.n().length + (a.c() == Main.class) + g.hi("n") + em.size() + gs + sw("Aa") +
      sw("BB") + sw("x") + mix(3, 4, 2.5, 1.5f, (byte) -3, (short) 9, 'c') + tr(1) + tr(3) + lbl +
      Lv.valueOf("LO") + (0.1 + 0.2) + Long.MIN_VALUE + Float.NaN + (-0.0 == 0.0 ? "z" : "n") + 1 / -0.0; } }
  """.trimIndent())

  @Test fun inheritanceAcrossApplicationAndLibraryTypes() = check("""
    import java.util.*; public class Main { interface A { default String n() { return "A"; } }
    interface B extends A { default String n() { return "B" + A.super.n(); } }
    static class X implements B { protected static int cnt = 2; protected String tag = "t";
    static int st() { return 5; } }
    static class Y extends X implements A { private String tag2 = "u";
    private int cnt2 = 40; String all() { return n() + tag + tag2 + cnt + cnt2 + st() + super.n(); } }
    static class My extends ArrayList<String> { private int size2 = 3; public boolean add(String s) { size2++;
      return super.add(s + size2); } int m() { return modCount > 0 ? size() + size2 : -1; } }
    static class Th extends Thread { private String res = ""; Th() { super("nm"); } public void run() {
      res = getName() + isDaemon(); } }
    static class Ex extends RuntimeException { private final int code; Ex(int c) { super("m" + c); code = c; }
      int code() { return code; } }
    public static String run() throws Exception { My m = new My(); m.add("k"); Th t = new Th(); t.start();
      t.join(); String r; try { throw new Ex(4); } catch (Ex e) { r = e.getMessage() + e.code(); }
      return new Y().all() + m + m.m() + t.res + r; } }
  """.trimIndent())
}
