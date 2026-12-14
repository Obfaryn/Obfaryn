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
 * Differential coverage for `RUNTIME`-retained annotations read back through reflection, which no
 * other fixture exercises as an execute-and-compare. The break points obfuscation can introduce:
 *
 *  - An annotation's *element names* live as UTF-8 strings inside the annotated element's
 *    `RuntimeVisible{,Parameter}Annotations` attribute, independent of the `@interface`'s element
 *    methods. If the rename pass renames `Marker.name()` -> `Marker.a()` but does not rewrite the
 *    matching element-name string on every use site, the annotation proxy can no longer satisfy
 *    `name()` (IncompleteAnnotationException / wrong default) -- a silent, reflective break.
 *  - `Class`-valued elements store a type descriptor that must be remapped in lock-step with class
 *    renaming, or `type()` resolves to the wrong class / throws.
 *  - `enum`-valued elements store the constant *name*; it must resolve against the (possibly renamed)
 *    enum, or `color()` throws `EnumConstantNotPresentException`.
 *  - Parameter annotations (`RuntimeVisibleParameterAnnotations`) and `AnnotationDefault` values must
 *    survive flatten + rename + call indirection.
 *
 * The reflection happens entirely *inside* the artifact under test, so a renamed annotation type /
 * element is internally consistent by construction -- any difference from the original is a genuine
 * retention or remap break, not a cross-artifact naming artifact. Members are located by
 * `isAnnotationPresent` (never by their renamed string names) and enum elements are compared by
 * `ordinal()`, so this test isolates *annotation* preservation from the separately-covered
 * member-name and enum-constant-name reflection hazards. Run under the full STRONG profile across
 * several seeds; `contract.*` is kept reachable by name and `app.Harness` resolved via the mapping.
 */
class AnnotationReflectionDifferentialTest {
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

  @Test fun runtimeAnnotationElementsAndReflectiveAccessArePreserved() {
    val input = compileAndPackage(
      sources = mapOf(
        "contract/Workload" to """
          package contract;
          public interface Workload { String run(int scenario, int arg) throws Throwable; }
        """.trimIndent(),
        "app/Color" to """
          package app;
          public enum Color { RED, GREEN, BLUE }
        """.trimIndent(),
        // A RUNTIME annotation used as an array element value inside Marker.
        "app/Tag" to """
          package app;
          import java.lang.annotation.*;
          @Retention(RetentionPolicy.RUNTIME)
          public @interface Tag { String k(); String v() default "?"; }
        """.trimIndent(),
        // The annotation under test: a String element (no default), an int with a default, a
        // Class-valued default, an enum-valued default, and a nested-annotation array default.
        "app/Marker" to """
          package app;
          import java.lang.annotation.*;
          @Retention(RetentionPolicy.RUNTIME)
          @Target({ElementType.TYPE, ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER})
          public @interface Marker {
            String name();
            int count() default 7;
            Class<?> type() default Object.class;
            Color color() default Color.RED;
            Tag[] tags() default {};
          }
        """.trimIndent(),
        // Annotated at type / field / method / parameter level, mixing explicit and default values.
        "app/Subject" to """
          package app;
          @Marker(name = "cls", type = String.class, color = Color.BLUE,
                  tags = { @Tag(k = "a", v = "1"), @Tag(k = "b") })
          public final class Subject {
            @Marker(name = "fld", count = 11)
            int field;

            @Marker(name = "mth")
            public int method(@Marker(name = "param", count = 3) int p) { return p; }
          }
        """.trimIndent(),
        "app/Harness" to """
          package app;
          import java.lang.annotation.Annotation;
          import java.lang.reflect.Field;
          import java.lang.reflect.Method;
          public final class Harness implements contract.Workload {
            // Locate members by annotation presence, never by their (renamed) names.
            private static Field annotatedField() {
              for (Field f : Subject.class.getDeclaredFields())
                if (f.isAnnotationPresent(Marker.class)) return f;
              throw new AssertionError("no annotated field");
            }
            private static Method annotatedMethod() {
              for (Method m : Subject.class.getDeclaredMethods())
                if (m.isAnnotationPresent(Marker.class)) return m;
              throw new AssertionError("no annotated method");
            }
            public String run(int scenario, int arg) throws Throwable {
              switch (scenario) {
                case 0: { // type-level: explicit String/Class/enum + nested-annotation array
                  Marker m = Subject.class.getAnnotation(Marker.class);
                  return "name=" + m.name() + ",count=" + m.count()
                       + ",type=" + m.type().getSimpleName() + ",color=" + m.color().ordinal()
                       + ",tags=" + m.tags().length
                       + ",t0=" + m.tags()[0].k() + ":" + m.tags()[0].v()
                       + ",t1=" + m.tags()[1].k() + ":" + m.tags()[1].v();
                }
                case 1: { // field-level: explicit name+count, color/type/tags from defaults
                  Marker m = annotatedField().getAnnotation(Marker.class);
                  return "name=" + m.name() + ",count=" + m.count() + ",color=" + m.color().ordinal();
                }
                case 2: { // method-level + parameter annotation
                  Method mth = annotatedMethod();
                  Marker m = mth.getAnnotation(Marker.class);
                  Annotation[] pas = mth.getParameterAnnotations()[0];
                  Marker pm = null;
                  for (Annotation a : pas) if (a instanceof Marker) pm = (Marker) a;
                  if (pm == null) throw new AssertionError("no parameter annotation");
                  return "m=" + m.name() + ",p=" + pm.name() + ",pc=" + pm.count();
                }
                case 3: { // AnnotationDefault values reached through the field marker
                  Marker m = annotatedField().getAnnotation(Marker.class);
                  return "type=" + m.type().getSimpleName() + ",color=" + m.color().ordinal()
                       + ",tags=" + m.tags().length;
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
      val output = dir.resolve("anno-$seed.jar")
      val result = Obfuscator(config.copy(seed = seed)).obfuscate(input, output)
      assertTrue(result.classesRenamed > 0 && result.methodsRenamed > 0, "rename pass must apply for seed=$seed")

      val mappedHarness = Files.readAllLines(requireNotNull(result.mapping))
        .first { it.startsWith("app/Harness -> ") }.substringAfter(" -> ").replace('/', '.')

      URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { transformedLoader ->
          val left = Workload(originalLoader, "app.Harness")
          val right = Workload(transformedLoader, mappedHarness)

          for (scenario in 0..3) {
            assertEquals(left.run(scenario, 0), right.run(scenario, 0), "seed=$seed scenario=$scenario")
          }

          // Engine-agnostic oracles: the retained annotation values must read back exactly.
          assertEquals(listOf("return", "name=cls,count=7,type=String,color=2,tags=2,t0=a:1,t1=b:?"), left.run(0, 0))
          assertEquals(listOf("return", "name=cls,count=7,type=String,color=2,tags=2,t0=a:1,t1=b:?"), right.run(0, 0))
          assertEquals(listOf("return", "name=fld,count=11,color=0"), left.run(1, 0))
          assertEquals(listOf("return", "name=fld,count=11,color=0"), right.run(1, 0))
          assertEquals(listOf("return", "m=mth,p=param,pc=3"), left.run(2, 0))
          assertEquals(listOf("return", "m=mth,p=param,pc=3"), right.run(2, 0))
          assertEquals(listOf("return", "type=Object,color=0,tags=0"), left.run(3, 0))
          assertEquals(listOf("return", "type=Object,color=0,tags=0"), right.run(3, 0))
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
