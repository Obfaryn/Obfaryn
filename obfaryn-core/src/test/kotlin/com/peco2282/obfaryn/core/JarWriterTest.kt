package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.context.ResourceEntry
import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.core.jar.JarWriter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import java.nio.file.Path
import java.util.jar.JarFile

class JarWriterTest {
  @TempDir lateinit var dir: Path

  @Test fun writesParentDirectoriesForClassLoaderPackageDiscovery() {
    val node = ClassNode().apply {
      version = Opcodes.V1_8
      access = Opcodes.ACC_PUBLIC
      name = "sample/deep/Example"
      superName = "java/lang/Object"
    }
    val context = ObfuscationContext(
      linkedMapOf(node.name to node),
      linkedMapOf("META-INF/services/example.Service" to
        ResourceEntry("META-INF/services/example.Service", byteArrayOf())),
    )
    val output = dir.resolve("output.jar")
    JarWriter().write(context, output)

    JarFile(output.toFile()).use { jar ->
      val entries = jar.entries().toList()
      assertEquals(entries.map { it.name }.distinct().size, entries.size)
      for (name in listOf("sample/", "sample/deep/", "META-INF/", "META-INF/services/")) {
        assertTrue(jar.getJarEntry(name)?.isDirectory == true, name)
      }
    }
  }

  @Test fun outputIsCompressedAndRemainsByteStable() {
    val node = ClassNode().apply {
      version = Opcodes.V1_8; access = Opcodes.ACC_PUBLIC
      name = "sample/Big"; superName = "java/lang/Object"
    }
    // A highly compressible resource, so BEST_COMPRESSION clearly beats the stored size.
    val payload = "ABCDEFGH".repeat(4096).toByteArray()
    val context = ObfuscationContext(linkedMapOf(node.name to node),
      linkedMapOf("data/blob.txt" to ResourceEntry("data/blob.txt", payload)))

    val a = dir.resolve("a.jar"); val b = dir.resolve("b.jar")
    JarWriter().write(context, a)
    JarWriter().write(context, b)

    JarFile(a.toFile()).use { jar ->
      val entry = jar.getJarEntry("data/blob.txt")
      assertEquals(java.util.zip.ZipEntry.DEFLATED, entry.method) { "entry must be deflated" }
      assertTrue(entry.compressedSize in 1 until payload.size.toLong()) {
        "compressed ${entry.compressedSize} should be well under ${payload.size}"
      }
      assertTrue(jar.getInputStream(entry).readBytes().contentEquals(payload)) { "content must round-trip" }
    }
    // Reproducible writes stay byte-identical under the higher compression level.
    assertTrue(java.nio.file.Files.readAllBytes(a).contentEquals(java.nio.file.Files.readAllBytes(b))) {
      "reproducible output must be deterministic"
    }
  }

  private fun classWith(method: MethodNode): ObfuscationContext {
    val node = ClassNode().apply {
      version = Opcodes.V1_8; access = Opcodes.ACC_PUBLIC
      name = "sample/Example"; superName = "java/lang/Object"
      methods.add(method)
    }
    return ObfuscationContext(linkedMapOf(node.name to node), linkedMapOf())
  }

  @Test fun reportsAnUnresolvedSupertypeAsAMissingDependencyNotInvalidBytecode() {
    // A branch merges two values whose types are not on the classpath; computing the frame at the
    // join forces the hierarchy resolver to find their common supertype, which it cannot.
    val yes = LabelNode(); val join = LabelNode()
    val method = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "pick",
      "(ZLmissing/A;Lmissing/B;)Ljava/lang/Object;", null, null).apply {
      instructions.add(VarInsnNode(Opcodes.ILOAD, 0))
      instructions.add(JumpInsnNode(Opcodes.IFEQ, yes))
      instructions.add(VarInsnNode(Opcodes.ALOAD, 1))
      instructions.add(JumpInsnNode(Opcodes.GOTO, join))
      instructions.add(yes)
      instructions.add(VarInsnNode(Opcodes.ALOAD, 2))
      instructions.add(join)
      instructions.add(InsnNode(Opcodes.ARETURN))
    }
    val error = assertThrows(IllegalStateException::class.java) {
      JarWriter().write(classWith(method), dir.resolve("mdep.jar"), recomputeFrames = true)
    }
    val message = error.message!!
    assertTrue("not on the classpath" in message, message)
    assertTrue("missing/A" in message || "missing/B" in message, message)
    assertFalse("failed bytecode verification" in message, message) // not mislabeled as invalid bytecode
  }

  @Test fun reportsInvalidBytecodeAndNamesTheSuspectNonStandardPass() {
    // IADD on two references is genuinely invalid; the data-flow verifier rejects it.
    val method = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "bad", "()V", null, null).apply {
      instructions.add(InsnNode(Opcodes.ACONST_NULL))
      instructions.add(InsnNode(Opcodes.ACONST_NULL))
      instructions.add(InsnNode(Opcodes.IADD))
      instructions.add(InsnNode(Opcodes.POP))
      instructions.add(InsnNode(Opcodes.RETURN))
    }
    val error = assertThrows(IllegalStateException::class.java) {
      JarWriter().write(classWith(method), dir.resolve("bad.jar"), verifyOutput = true,
        nonStandardTransformerIds = listOf("acme-pack", "acme-pack"))
    }
    val message = error.message!!
    assertTrue("failed bytecode verification" in message, message)
    assertTrue("sample/Example" in message, message)
    assertTrue("acme-pack" in message, message) // the suspect extension pass, de-duplicated
    assertFalse("not on the classpath" in message, message)
  }
}
