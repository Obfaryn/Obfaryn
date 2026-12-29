package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.fixtures.DifferentialRun
import com.peco2282.obfaryn.core.transformer.VirtualizationSelectionMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Serialization finds hooks and lambda factories by name; losing one is silent or fails only at run time. */
class SerializationHookRenamingTest {
  @TempDir lateinit var dir: Path
  private val config = ObfuscationConfig(applicationPackages = listOf("app"), seed = 42,
    keep = listOf("app.Main#run()Ljava/lang/String;"), excludeRenaming = listOf("app/Main"), verifyOutput = true)
  private val copy = """
    @SuppressWarnings("unchecked") static <T> T copy(T value) throws Exception {
      java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
      new java.io.ObjectOutputStream(bytes).writeObject(value);
      return (T) new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray())) {
        protected Class<?> resolveClass(java.io.ObjectStreamClass d) throws java.io.IOException, ClassNotFoundException {
          try { return Class.forName(d.getName(), false, Main.class.getClassLoader()); }
          catch (ClassNotFoundException e) { return super.resolveClass(d); }
        }
      }.readObject();
    }
  """.trimIndent()

  @Test fun hooksOfATransitivelySerializableClassKeepTheirNames() {
    assertEquals("6/true/8", DifferentialRun.java(dir, config, mapOf(
      "app/Main" to """package app; public class Main { $copy
        public static String run() throws Exception {
          Custom c = new Custom(); c.v = 3; Failure f = new Failure();
          return copy(c).v + "/" + (copy(Single.ONE) == Single.ONE) + "/" + copy(f).extra; } }""",
      "app/Parent" to "package app; public class Parent implements java.io.Serializable { int z; }",
      "app/Custom" to """package app; public class Custom extends Parent { transient int v;
        private void writeObject(java.io.ObjectOutputStream o) throws java.io.IOException { o.defaultWriteObject(); o.writeInt(v * 2); }
        private void readObject(java.io.ObjectInputStream i) throws java.io.IOException, ClassNotFoundException { i.defaultReadObject(); v = i.readInt(); } }""",
      "app/Single" to """package app; public class Single extends Parent { static final Single ONE = new Single();
        protected Object readResolve() { return ONE; } }""",
      "app/Failure" to """package app; public class Failure extends RuntimeException { transient int extra;
        private void readObject(java.io.ObjectInputStream i) throws java.io.IOException, ClassNotFoundException { i.defaultReadObject(); extra = 8; } }""",
    )))
  }

  private val lambdas = mapOf(
    "app/Main" to "package app; public class Main { $copy public static String run() throws Exception { return Worker.go(); } }",
    "app/Mapper" to "package app; public interface Mapper extends java.io.Serializable { Value map(Value value); }",
    "app/Value" to "package app; public class Value { final int amount; Value(int amount) { this.amount = amount; } }",
    "app/Worker" to """package app; import java.util.function.Supplier; class Worker {
      static Value plus(Value value) { return new Value(value.amount + 7); }
      static String go() throws Exception { int factor = 3;
        Mapper capture = value -> new Value(value.amount * factor); Mapper reference = Worker::plus;
        Supplier<String> text = (Supplier<String> & java.io.Serializable) () -> "text";
        return Main.copy(capture).map(new Value(5)).amount + "/" + Main.copy(reference).map(new Value(1)).amount + "/" + Main.copy(text).get(); } }""",
  )

  @Test fun serializableLambdasCanStillBeDeserialized() {
    assertEquals("15/8/text", DifferentialRun.java(dir, config, lambdas))
  }

  @Test fun serializableLambdasSurviveVirtualizationAndRelocation() {
    assertEquals("15/8/text", DifferentialRun.java(dir, config.copy(virtualizeMethods = listOf("app/Worker.*"),
      virtualizationSelectionMode = VirtualizationSelectionMode.ELIGIBLE, virtualizeFollowLambdas = true,
      flattenPackages = true, targetPackage = "hidden"), lambdas))
  }
}
