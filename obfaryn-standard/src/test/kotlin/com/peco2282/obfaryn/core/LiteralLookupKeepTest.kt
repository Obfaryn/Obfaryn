package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.fixtures.DifferentialRun
import com.peco2282.obfaryn.standard.AssemblyModule
import com.peco2282.obfaryn.standard.AssemblySession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Literal names handed to JDK lookups other than `Class.getField`/`MethodHandles.Lookup` finders. */
class LiteralLookupKeepTest {
  @TempDir lateinit var dir: Path
  private val config = ObfuscationConfig(applicationPackages = listOf("app"), seed = 42,
    keep = listOf("app.Main"), verifyOutput = true)
  private fun main(body: String) =
    "app/Main" to "package app; public class Main { public static String run() throws Exception { return \"\" + $body; } }"

  @Test fun atomicFieldUpdaterTargetsAreKept() {
    assertEquals("1/2/y", DifferentialRun.java(dir, config, mapOf(main("new Counter().go()"),
      "app/Counter" to """package app; import java.util.concurrent.atomic.*; public class Counter {
        private volatile int state; private volatile long total = 1; private volatile String ref = "x"; private int other = 0;
        private static final AtomicIntegerFieldUpdater<Counter> STATE = AtomicIntegerFieldUpdater.newUpdater(Counter.class, "state");
        private static final AtomicLongFieldUpdater<Counter> TOTAL = AtomicLongFieldUpdater.newUpdater(Counter.class, "total");
        private static final AtomicReferenceFieldUpdater<Counter, String> REF =
          AtomicReferenceFieldUpdater.newUpdater(Counter.class, String.class, "ref");
        String go() { REF.set(this, "y"); return STATE.incrementAndGet(this) + other + "/" + TOTAL.incrementAndGet(this) + "/" + ref; } }""",
    )))
    val mapping = String(Files.readAllBytes(dir.resolve("output.mapping.txt")))
    assertEquals(true, "Counter.other:I ->" in mapping, "unrelated fields are still renamed")
  }

  @Test fun arrayAndLookupClassNamesAreKept() {
    assertEquals("true/true/true", DifferentialRun.java(dir, config, mapOf(
      main("""(Class.forName("[Lapp.One;").getComponentType() == One.class) + "/" +
        (Class.forName("[[Lapp.Two;", false, Main.class.getClassLoader()) == Two[][].class) + "/" +
        (java.lang.invoke.MethodHandles.lookup().findClass("app.Three") == Three.class)"""),
      "app/One" to "package app; public class One { }",
      "app/Two" to "package app; public class Two { }",
      "app/Three" to "package app; public class Three { }",
    ), release = 9))
  }

  @Test fun classBasedResourceBundlesAreKept() {
    fun bundle(name: String, value: String) = "app/$name" to """package app; public class $name extends java.util.ListResourceBundle {
      protected Object[][] getContents() { return new Object[][]{{"key", "$value"}}; } }"""
    assertEquals("root/localized", DifferentialRun.java(dir, config, mapOf(
      main("""java.util.ResourceBundle.getBundle("app.Texts", java.util.Locale.ROOT).getString("key") + "/" +
        java.util.ResourceBundle.getBundle("app.Texts", new java.util.Locale("ja")).getString("key")"""),
      bundle("Texts", "root"), bundle("Texts_ja", "localized"),
    )))
  }

  @Test fun literalReflectionIntoASiblingArtifactOfAnAssemblyIsKept() {
    val api = DifferentialRun.compile(dir.resolve("api"), mapOf(
      "api/Store" to """package api; public class Store { private int amount = 4; private int hidden = 5;
        private int read(int x) { return x + hidden; } }"""))
    val app = DifferentialRun.compile(dir.resolve("app"), mapOf(main(
      """read() + "/" + call(); }
        static int read() throws Exception { java.lang.reflect.Field f = api.Store.class.getDeclaredField("amount");
          f.setAccessible(true); return f.getInt(new api.Store()); }
        static Object call() throws Exception { java.lang.reflect.Method m = api.Store.class.getDeclaredMethod("read", int.class);
          m.setAccessible(true); return m.invoke(new api.Store(), 1)""")), classpath = listOf(api))
    val outputs = listOf("api", "app").map { dir.resolve("$it-out.jar") }
    AssemblySession(listOf(AssemblyModule("api", api, outputs[0], config.copy(applicationPackages = listOf("api"))),
      AssemblyModule("app", app, outputs[1], config)), config).run()
    assertEquals("4/6", DifferentialRun.run(app, listOf(api)))
    assertEquals("4/6", DifferentialRun.run(outputs[1], listOf(outputs[0])))
  }
}
