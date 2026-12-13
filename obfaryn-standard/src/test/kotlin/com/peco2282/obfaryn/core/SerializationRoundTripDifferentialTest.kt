package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.api.protection.TransformationBudget
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * Differential coverage for `java.io` serialization, which no other fixture exercises: an
 * `ObjectOutputStream` -> `ObjectInputStream` round-trip that depends on the JVM's *reflective*
 * serialization callbacks being preserved by name across obfuscation. These are the break points:
 *
 *  - `private void writeObject(ObjectOutputStream)` / `readObject(ObjectInputStream)` are located by
 *    exact name+descriptor; renaming them makes serialization fall back to the default form silently
 *    (no exception, wrong state) -- the worst kind of non-preservation.
 *  - `Object readResolve()` / `writeReplace()` govern instance identity and the serialization-proxy
 *    pattern; renaming them changes object identity after a round-trip.
 *  - `Externalizable` requires a public no-arg constructor, invoked reflectively on read; removing or
 *    changing it throws `InvalidClassException`.
 *  - `transient` fields and an explicit `serialVersionUID` must survive the transform.
 *
 * Each scenario serializes and deserializes entirely *within* the artifact under test, so renaming is
 * internally consistent by construction -- any difference from the original is a genuine callback or
 * constructor break, not a cross-version stream-name artifact. Run under the full STRONG profile
 * (rename + flatten + strings + numbers + integer arithmetic + light control flow + call indirection)
 * across multiple seeds; `contract.*` is kept reachable by name and `app.Harness` resolved via the
 * mapping.
 */
class SerializationRoundTripDifferentialTest {
  @TempDir lateinit var dir: Path

  private fun compileAndPackage(sources: Map<String, String>): Path {
    val files = sources.map { (name, source) ->
      dir.resolve("sources/$name.java").also { Files.createDirectories(it.parent); Files.write(it, source.toByteArray()) }
    }
    val classes = dir.resolve("classes-${sources.hashCode()}"); Files.createDirectories(classes)
    val diagnostics = ByteArrayOutputStream()
    val args = listOf("--release", "21", "-d", classes.toString()) + files.map(Path::toString)
    val exit = ToolProvider.getSystemJavaCompiler().run(null, ByteArrayOutputStream(), diagnostics, *args.toTypedArray())
    assertEquals(0, exit, diagnostics.toString())
    val input = dir.resolve("input-${sources.hashCode()}.jar")
    JarOutputStream(Files.newOutputStream(input)).use { jar ->
      Files.walk(classes).use { paths ->
        paths.filter { it.toString().endsWith(".class") }.sorted().forEach {
          jar.putNextEntry(JarEntry(classes.relativize(it).toString().replace('\\', '/')))
          jar.write(Files.readAllBytes(it)); jar.closeEntry()
        }
      }
    }
    return input
  }

  @Test fun serializationCallbacksTransientAndExternalizableArePreserved() {
    val input = compileAndPackage(
      sources = mapOf(
        "contract/Workload" to """
          package contract;
          public interface Workload { String run(int scenario, int arg) throws Throwable; }
        """.trimIndent(),
        "app/Io" to """
          package app;
          import java.io.*;
          public final class Io {
            static byte[] ser(Object o) throws IOException {
              ByteArrayOutputStream bos = new ByteArrayOutputStream();
              try (ObjectOutputStream oos = new ObjectOutputStream(bos)) { oos.writeObject(o); }
              return bos.toByteArray();
            }
            static Object de(byte[] b) throws IOException, ClassNotFoundException {
              try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(b))) { return ois.readObject(); }
            }
          }
        """.trimIndent(),
        // Custom writeObject/readObject: value is XOR-masked on the wire, and the *transient* `cached`
        // field is reconstructed in readObject. If readObject is renamed away, cached stays 0.
        "app/Secret" to """
          package app;
          import java.io.*;
          public final class Secret implements Serializable {
            private static final long serialVersionUID = 7L;
            int value; transient int cached;
            Secret(int value) { this.value = value; this.cached = value * 2; }
            private void writeObject(ObjectOutputStream out) throws IOException {
              out.defaultWriteObject();
              out.writeInt(value ^ 0x5A5A5A5A);
            }
            private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
              in.defaultReadObject();
              this.value = in.readInt() ^ 0x5A5A5A5A;
              this.cached = this.value * 2;
            }
          }
        """.trimIndent(),
        // Externalizable requires a public no-arg constructor invoked reflectively on read.
        "app/Ext" to """
          package app;
          import java.io.*;
          public final class Ext implements Externalizable {
            int a; String b;
            public Ext() {}
            Ext(int a, String b) { this.a = a; this.b = b; }
            public void writeExternal(ObjectOutput out) throws IOException { out.writeInt(a * 3); out.writeUTF(b); }
            public void readExternal(ObjectInput in) throws IOException { this.a = in.readInt() / 3; this.b = in.readUTF(); }
          }
        """.trimIndent(),
        // readResolve: a serialized instance resolves back to the canonical singleton.
        "app/Canonical" to """
          package app;
          import java.io.*;
          public final class Canonical implements Serializable {
            private static final long serialVersionUID = 1L;
            static final Canonical INSTANCE = new Canonical();
            private Object readResolve() { return INSTANCE; }
          }
        """.trimIndent(),
        // writeReplace serialization-proxy: Data is written as Proxy, read back as Data via readResolve.
        "app/Data" to """
          package app;
          import java.io.*;
          public final class Data implements Serializable {
            private static final long serialVersionUID = 2L;
            final int x;
            Data(int x) { this.x = x; }
            private Object writeReplace() { return new Proxy(x); }
            private static final class Proxy implements Serializable {
              private static final long serialVersionUID = 3L;
              final int x; Proxy(int x) { this.x = x; }
              private Object readResolve() { return new Data(x + 1); }
            }
          }
        """.trimIndent(),
        "app/Harness" to """
          package app;
          public final class Harness implements contract.Workload {
            public String run(int scenario, int arg) throws Throwable {
              switch (scenario) {
                case 0: {
                  Secret s = (Secret) Io.de(Io.ser(new Secret(arg)));
                  return "value=" + s.value + ",cached=" + s.cached;
                }
                case 1: {
                  Ext e = (Ext) Io.de(Io.ser(new Ext(arg, "x" + arg)));
                  return "a=" + e.a + ",b=" + e.b;
                }
                case 2: {
                  Object back = Io.de(Io.ser(Canonical.INSTANCE));
                  return "same=" + (back == Canonical.INSTANCE);
                }
                case 3: {
                  Data d = (Data) Io.de(Io.ser(new Data(arg)));
                  return "x=" + d.x; // readResolve on the proxy adds 1
                }
                default: throw new UnsupportedOperationException("scenario");
              }
            }
          }
        """.trimIndent(),
      ),
    )

    val config = ObfuscationConfig(
      applicationPackages = listOf("app"),
      protectionLevel = ProtectionLevel.STRONG,
      stringEncryption = true, numberObfuscation = true,
      renameClasses = true, renameMethods = true, renameFields = true,
      flattenPackages = true, targetPackage = "app", stripGenericSignatures = true,
      integerArithmetic = true, maxArithmeticOperationsPerMethod = 4,
      controlFlowMode = ControlFlowMode.LIGHT, callIndirection = true, prelinkCalls = true,
      excludeVirtualization = listOf(".*"), verifyOutput = true,
      transformationBudget = TransformationBudget(10000, 256, 1024, 300, 60000),
    )

    for (seed in listOf(0L, 1L, 20261214L, Long.MIN_VALUE)) {
      val output = dir.resolve("ser-$seed.jar")
      val result = Obfuscator(config.copy(seed = seed)).obfuscate(input, output)
      assertTrue(result.classesRenamed > 0 && result.methodsRenamed > 0, "rename pass must apply for seed=$seed")

      val mappedHarness = Files.readAllLines(requireNotNull(result.mapping))
        .first { it.startsWith("app/Harness -> ") }.substringAfter(" -> ").replace('/', '.')

      URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { transformedLoader ->
          val left = Workload(originalLoader, "app.Harness")
          val right = Workload(transformedLoader, mappedHarness)

          fun differential(scenario: Int, arg: Int) =
            assertEquals(left.run(scenario, arg), right.run(scenario, arg), "seed=$seed scenario=$scenario arg=$arg")

          for (arg in intArrayOf(Int.MIN_VALUE, -97, -1, 0, 1, 42, 1000, Int.MAX_VALUE)) {
            differential(0, arg) // custom writeObject/readObject + transient reconstruction
            differential(1, arg) // Externalizable + public no-arg ctor
            differential(2, arg) // readResolve singleton identity
            differential(3, arg) // writeReplace serialization proxy
          }

          // Engine-agnostic oracles: the custom callbacks and proxy must round-trip these exactly.
          assertEquals(listOf("return", "value=5,cached=10"), left.run(0, 5))
          assertEquals(listOf("return", "value=5,cached=10"), right.run(0, 5))
          assertEquals(listOf("return", "a=7,b=x7"), left.run(1, 7))
          assertEquals(listOf("return", "a=7,b=x7"), right.run(1, 7))
          assertEquals(listOf("return", "same=true"), left.run(2, 0))
          assertEquals(listOf("return", "same=true"), right.run(2, 0))
          assertEquals(listOf("return", "x=42"), left.run(3, 41)) // proxy readResolve adds 1
          assertEquals(listOf("return", "x=42"), right.run(3, 41))
        }
      }
    }
  }

  private class Workload(loader: ClassLoader, harness: String) {
    private val api = loader.loadClass("contract.Workload")
    private val instance = loader.loadClass(harness).getConstructor().newInstance()
    private val run = api.getMethod("run", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    fun run(scenario: Int, arg: Int): Any = try {
      listOf("return", run.invoke(instance, scenario, arg))
    } catch (e: InvocationTargetException) {
      listOf("throw", e.targetException.javaClass.name, e.targetException.message)
    }
  }
}
