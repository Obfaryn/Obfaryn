package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.core.transformer.VirtualizationAnalyzer
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.writeText

/**
 * `requiredVirtualized` makes "these methods MUST stay virtualized" a build-time contract. It closes
 * the gap `requireEligible` leaves open: a specific core method dropping out of selection (a renamed
 * or deleted selector, a removed `@Virtualize`) passes `requireEligible` silently as long as some
 * other method is still selected. Here `loop` is an eligible selected method, `untouched` is not
 * selected, and `bad` (a `synchronized` body) is selected but ineligible.
 */
class RequiredVirtualizedTest {
  @TempDir lateinit var dir: Path

  private fun calc(): List<ClassNode> {
    val source = dir.resolve("Calc.java")
    source.writeText(
      """
      public class Calc {
        public static int loop(int n) { int sum = 0; for (int i = 0; i < n; i++) sum += i * 3; return sum; }
        public static int untouched(int a) { return a + 41; }
        public static int bad(int a) { synchronized (Calc.class) { return a + 1; } }
      }
      """.trimIndent(),
    )
    check(0 == ToolProvider.getSystemJavaCompiler().run(null, null, null,
      "--release", "17", "-d", dir.toString(), source.toString()))
    val node = ClassNode()
    ClassReader(Files.readAllBytes(dir.resolve("Calc.class"))).accept(node, 0)
    return listOf(node)
  }

  // Select loop (eligible) and bad (selected but ineligible: synchronized); leave untouched unselected.
  private fun report() = VirtualizationAnalyzer(listOf("Calc\\.loop\\(I\\)I", "Calc\\.bad\\(I\\)I")).analyze(calc())

  @Test fun `a pattern matching a selected eligible method passes`() {
    assertDoesNotThrow { report().requireVirtualized(listOf("Calc\\.loop")) }
  }

  @Test fun `an empty contract is a no-op`() {
    assertDoesNotThrow { report().requireVirtualized(emptyList()) }
  }

  @Test fun `a pattern matching no selected method fails`() {
    val error = assertThrows(IllegalArgumentException::class.java) {
      report().requireVirtualized(listOf("Calc\\.untouched"))
    }
    assertTrue(error.message!!.contains("Calc\\.untouched")) { error.message!! }
    assertTrue(error.message!!.contains("Required virtualization missing")) { error.message!! }
  }

  @Test fun `a pattern matching only a selected but ineligible method fails`() {
    // `bad` is selected yet ineligible (synchronized), so it is not actually virtualized: the contract
    // must reject it rather than count a method that ships in plaintext.
    assertThrows(IllegalArgumentException::class.java) {
      report().requireVirtualized(listOf("Calc\\.bad"))
    }
  }

  @Test fun `all patterns must match or the build fails`() {
    val error = assertThrows(IllegalArgumentException::class.java) {
      report().requireVirtualized(listOf("Calc\\.loop", "Calc\\.untouched"))
    }
    assertTrue(error.message!!.contains("Calc\\.untouched")) { error.message!! }
    assertTrue(!error.message!!.contains("Calc\\.loop\"")) { "the satisfied pattern must not be listed: ${error.message}" }
  }
}
