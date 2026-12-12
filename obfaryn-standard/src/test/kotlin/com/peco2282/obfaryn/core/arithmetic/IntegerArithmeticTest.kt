package com.peco2282.obfaryn.core.arithmetic

import com.peco2282.obfaryn.core.*
import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import java.net.URLClassLoader
import java.nio.file.Path
import java.util.Random
import java.util.jar.JarFile

class IntegerArithmeticTest {
  @TempDir lateinit var dir: Path

  @Test fun modularOverflowWideValuesAndOperandSideEffectsMatchOriginal() {
    val input = JavaJarFixture.compile(dir, mapOf("app/Arithmetic" to """
      package app; public class Arithmetic {
        public static int trace;
        private static int next(int n) { trace = trace * 10 + n; return n; }
        public static int sideEffects() { trace = 0; return next(1) + next(2) - next(3); }
        public static int ints(int a, int b) { return ((a + b) ^ (a - b)) + (a ^ b); }
        public static long longs(long a, long b) { return ((a + b) ^ (a - b)) + (a ^ b); }
        public static double floating(double a, double b) { return a + b; }
        public static int ishl(int a, int b) { return a << b; }
        public static int ishr(int a, int b) { return a >> b; }
        public static int iushr(int a, int b) { return a >>> b; }
        public static long lshl(long a, int b) { return a << b; }
        public static long lshr(long a, int b) { return a >> b; }
        public static long lushr(long a, int b) { return a >>> b; }
        // next(5) runs first, then next(33); 33 is masked to 1, so the result is 10 and trace is 83.
        public static int shiftSideEffects() { trace = 0; return next(5) << next(33); }
      }
    """.trimIndent()))
    URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
      val original = originalLoader.loadClass("app.Arithmetic")
      for (seed in 0L..3L) {
        val output = dir.resolve("arith-$seed.jar")
        val result = Obfuscator(ObfuscationConfig(integerArithmetic = true, applicationPackages = listOf("app"),
          stringEncryption = false, numberObfuscation = false, renameClasses = false, renameMethods = false,
          renameFields = false, seed = seed, verifyOutput = true)).obfuscate(input, output)
        assertTrue(result.transformerReports.single { it.id == "integer-arithmetic" }.metrics.getValue("transformed") > 0)
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { loader ->
          val cls = loader.loadClass("app.Arithmetic")
          val ints = arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
          val longs = arrayOf(Long::class.javaPrimitiveType, Long::class.javaPrimitiveType)
          val random = Random(seed)
          val values = listOf(Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L, 1L) + List(300) { random.nextLong() }
          for ((a, b) in values.zip(values.reversed())) {
            assertEquals(original.getMethod("ints", *ints).invoke(null, a.toInt(), b.toInt()), cls.getMethod("ints", *ints).invoke(null, a.toInt(), b.toInt()))
            assertEquals(original.getMethod("longs", *longs).invoke(null, a, b), cls.getMethod("longs", *longs).invoke(null, a, b))
          }
          assertEquals(original.getMethod("sideEffects").invoke(null), cls.getMethod("sideEffects").invoke(null))
          assertEquals(123, cls.getField("trace").getInt(null))
          // Shift counts crossing the JVM mask boundary (>= width, negative, exact multiples) only
          // round-trip correctly if the rewrite respects `& 0x1f` / `& 0x3f`.
          val intShift = arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
          val longShift = arrayOf(Long::class.javaPrimitiveType, Int::class.javaPrimitiveType)
          val counts = (listOf(0, 1, 7, 31, 32, 33, 63, 64, 65, -1, -31, Int.MIN_VALUE, Int.MAX_VALUE)
            + List(50) { random.nextInt() }).distinct()
          val shiftValues = listOf(0L, 1L, -1L, 42L, Long.MIN_VALUE, Long.MAX_VALUE, 0x0123456789ABCDEFL)
          for (value in shiftValues) {
            for (shift in counts) {
              for (name in listOf("ishl", "ishr", "iushr")) {
                assertEquals(original.getMethod(name, *intShift).invoke(null, value.toInt(), shift),
                  cls.getMethod(name, *intShift).invoke(null, value.toInt(), shift), "$name($value, $shift)")
              }
              for (name in listOf("lshl", "lshr", "lushr")) {
                assertEquals(original.getMethod(name, *longShift).invoke(null, value, shift),
                  cls.getMethod(name, *longShift).invoke(null, value, shift), "$name($value, $shift)")
              }
            }
          }
          assertEquals(original.getMethod("shiftSideEffects").invoke(null), cls.getMethod("shiftSideEffects").invoke(null))
          assertEquals(83, cls.getField("trace").getInt(null))
          val doubles = arrayOf(Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
          for (value in listOf(Double.NaN, -0.0, 0.0, Double.POSITIVE_INFINITY, Double.MIN_VALUE)) {
            val expected = original.getMethod("floating", *doubles).invoke(null, value, -0.0) as Double
            val actual = cls.getMethod("floating", *doubles).invoke(null, value, -0.0) as Double
            assertEquals(expected.toRawBits(), actual.toRawBits())
          }
        }
        // Prove the shift count is actually rewritten, so the differential checks above cannot pass
        // vacuously: the original `a << b` has no IADD, the rewritten one injects exactly one.
        val node = ClassNode()
        JarFile(output.toFile()).use { jar ->
          ClassReader(jar.getInputStream(jar.getJarEntry("app/Arithmetic.class")).use { it.readBytes() }).accept(node, 0)
        }
        for (shiftMethod in listOf("ishl", "lshl")) {
          val method = node.methods.single { it.name == shiftMethod }
          val adds = method.instructions.toArray().count { it is InsnNode && it.opcode == Opcodes.IADD }
          assertEquals(1, adds, "$shiftMethod should have exactly one injected IADD for its shift count")
        }
      }
    }
  }
}
