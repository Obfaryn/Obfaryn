package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.protection.ControlFlowMode
import com.peco2282.obfaryn.core.fixtures.JavaJarFixture
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator

/**
 * Behavior-preservation coverage for `integrityKeyBinding=KEY` and `chainedKeys=LINEAR` over a RICH
 * multi-class fixture with many string-decode sites spread across methods and classes. The existing
 * IntegrityKeyBindingTest and ChainedKeysTest each drive only a single hand-built ASM class; this adds
 * the real-compiler, multi-site differential they lack:
 *
 *  - KEY: the sealed, key-bound archive must decode byte-for-byte to the same runtime behavior as the
 *    original across every class/site; OFF and DETECT stay byte-identical to each other on this richer
 *    input while KEY differs; KEY is reproducible.
 *  - LINEAR chaining: every linked decode site must still produce the original behavior; OFF rebuilds
 *    byte-identically and LINEAR differs from OFF.
 *
 * A failure here is a behavior-non-preservation bug candidate in the key path, not a test to relax.
 */
class KeyBindingRichFixtureDifferentialTest {
  @TempDir lateinit var dir: Path

  private fun fixture(): Path = JavaJarFixture.compile(dir, mapOf(
    "contract/Workload" to """
      package contract;
      public interface Workload { String run(int scenario, int arg) throws Exception; }
    """.trimIndent(),
    "app/Story" to """
      package app;
      final class Story {
        // Many literals across distinct methods -> distinct decode sites for the chain graph.
        static String intro(int a) { return "once-" + a + "-upon" + (a > 0 ? "-a-time" : "-ago"); }
        static String middle(int a) { return "the\u0000quick😀brown:" + Integer.toBinaryString(a); }
        static String outro(int a) { return "fin:" + ("x".concat("y").concat("z")) + ":" + (a ^ 0x5A5A); }
        static String all(int a) { return intro(a) + "|" + middle(a) + "|" + outro(a); }
      }
    """.trimIndent(),
    "app/Ledger" to """
      package app;
      final class Ledger {
        private static final String TAG = "ledger";
        static String post(int a) {
          long bal = 999999937L;
          for (int i = 1; i <= 6; i++) bal = bal * 1000003L + (a ^ (i * 48611));
          return TAG + ":" + bal + ":" + (bal % 7) + ":" + Long.toHexString(bal);
        }
      }
    """.trimIndent(),
    "app/Harness" to """
      package app;
      public final class Harness implements contract.Workload {
        public String run(int scenario, int arg) {
          switch (scenario) {
            case 0: return Story.intro(arg);
            case 1: return Story.middle(arg);
            case 2: return Story.outro(arg);
            case 3: return Story.all(arg);
            case 4: return Ledger.post(arg);
            default: return Story.all(arg) + "#" + Ledger.post(arg);
          }
        }
      }
    """.trimIndent(),
  ))

  private val args = intArrayOf(Int.MIN_VALUE, -97, -1, 0, 1, 2, 7, 42, 1000, Int.MAX_VALUE)

  private fun keys(): Pair<Path, Path> {
    val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val secret = dir.resolve("private.der"); val public = dir.resolve("public.der")
    Files.write(secret, pair.private.encoded); Files.write(public, pair.public.encoded)
    return secret to public
  }

  private fun assertRunsLikeOriginal(input: Path, output: Path) {
    URLClassLoader(arrayOf(input.toUri().toURL()), null).use { originalLoader ->
      URLClassLoader(arrayOf(output.toUri().toURL()), null).use { obfuscatedLoader ->
        val left = Workload(originalLoader)
        val right = Workload(obfuscatedLoader)
        for (scenario in 0..5) for (arg in args)
          assertEquals(left.run(scenario, arg), right.run(scenario, arg),
            "output diverged from original: scenario=$scenario arg=$arg")
      }
    }
  }

  @Test fun keyBindingDecodesRichFixtureAndOffDetectStayByteIdentical() {
    val input = fixture()
    val (secret, public) = keys()
    fun cfg(binding: IntegrityKeyBinding) = ObfuscationConfig(
      integrityPrivateKey = secret, integrityPublicKey = public, integrityKeyBinding = binding,
      stringEncryption = true, numberObfuscation = false,
      renameClasses = false, renameMethods = false, renameFields = false,
      seed = 7, verifyOutput = true)
    val off = dir.resolve("off.jar"); val detect = dir.resolve("detect.jar")
    val key = dir.resolve("key.jar"); val keyRepeat = dir.resolve("key-repeat.jar")
    Obfuscator(cfg(IntegrityKeyBinding.OFF)).obfuscate(input, off)
    Obfuscator(cfg(IntegrityKeyBinding.DETECT)).obfuscate(input, detect)
    Obfuscator(cfg(IntegrityKeyBinding.KEY)).obfuscate(input, key)
    Obfuscator(cfg(IntegrityKeyBinding.KEY)).obfuscate(input, keyRepeat)

    assertRunsLikeOriginal(input, key) // the whole point: bound archive still runs identically
    assertArrayEquals(Files.readAllBytes(off), Files.readAllBytes(detect)) {
      "OFF and DETECT must be byte-identical on a rich fixture"
    }
    assertFalse(Files.readAllBytes(off).contentEquals(Files.readAllBytes(key)),
      "KEY must change the artifact versus OFF")
    assertArrayEquals(Files.readAllBytes(key), Files.readAllBytes(keyRepeat)) {
      "KEY build must be reproducible"
    }
  }

  @Test fun keyBindingDecodesRichFixtureUnderRenaming() {
    val input = fixture()
    val (secret, public) = keys()
    val output = dir.resolve("key-renamed.jar")
    Obfuscator(ObfuscationConfig(
      integrityPrivateKey = secret, integrityPublicKey = public, integrityKeyBinding = IntegrityKeyBinding.KEY,
      chainedKeys = ChainedKeys.LINEAR, excludeRenaming = listOf("app/Harness", "contract/Workload"),
      seed = 7, verifyOutput = true)).obfuscate(input, output)
    assertRunsLikeOriginal(input, output)
  }

  @Test fun keyBindingComposesWithControlFlowAndNumberObfuscation() {
    // Composition coverage: integrityKeyBinding=KEY together with control-flow flattening (DISPATCH)
    // and number obfuscation must still decode the rich fixture byte-for-byte. The prior key-binding
    // tests drove KEY only alongside string encryption, so the three frame-recomputing body passes
    // (strings order 20, control-flow order 35, numbers) had never run together with key-seed baking
    // on one archive. (This also pins the behavior an audit finding suspected could VerifyError via a
    // frame-stripped carrier; in practice the key-seed carrier is a straight-line synthetic `(III)I`
    // method that the control-flow pass skips as having no control-flow edges, so no frame is lost.)
    val input = fixture()
    val (secret, public) = keys()
    val output = dir.resolve("key-flattened.jar")
    Obfuscator(ObfuscationConfig(
      integrityPrivateKey = secret, integrityPublicKey = public, integrityKeyBinding = IntegrityKeyBinding.KEY,
      controlFlowMode = ControlFlowMode.DISPATCH,
      stringEncryption = true, numberObfuscation = true,
      renameClasses = false, renameMethods = false, renameFields = false,
      seed = 7, verifyOutput = true)).obfuscate(input, output)
    assertRunsLikeOriginal(input, output)
  }

  @Test fun chainedKeysLinearPreservesBehaviorOnRichFixture() {
    val input = fixture()
    fun cfg(mode: ChainedKeys) = ObfuscationConfig(
      chainedKeys = mode, stringEncryption = true, numberObfuscation = false,
      renameClasses = false, renameMethods = false, renameFields = false,
      seed = 7, verifyOutput = true)
    val off = dir.resolve("c-off.jar"); val offRepeat = dir.resolve("c-off-repeat.jar")
    val linear = dir.resolve("c-linear.jar")
    Obfuscator(cfg(ChainedKeys.OFF)).obfuscate(input, off)
    Obfuscator(cfg(ChainedKeys.OFF)).obfuscate(input, offRepeat)
    Obfuscator(cfg(ChainedKeys.LINEAR)).obfuscate(input, linear)

    assertRunsLikeOriginal(input, linear) // linked decode sites must still produce original behavior
    assertArrayEquals(Files.readAllBytes(off), Files.readAllBytes(offRepeat)) {
      "chainedKeys=OFF must rebuild byte-identically"
    }
    assertFalse(Files.readAllBytes(off).contentEquals(Files.readAllBytes(linear)),
      "LINEAR must change the artifact versus OFF")
  }

  private inner class Workload(loader: ClassLoader) {
    private val api = loader.loadClass("contract.Workload")
    private val instance = loader.loadClass("app.Harness").getConstructor().newInstance()
    private val run = api.getMethod("run", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    fun run(scenario: Int, arg: Int): Any = try {
      listOf("return", run.invoke(instance, scenario, arg))
    } catch (e: InvocationTargetException) {
      listOf("throw", e.targetException.javaClass.name, e.targetException.message)
    }
  }
}
