package com.peco2282.obfaryn.core.integrity

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.core.context.ObfuscationContext as ArchiveContext
import com.peco2282.obfaryn.core.jar.jarDirectoryNames
import com.peco2282.obfaryn.core.jar.manifestFirst
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.SimpleRemapper
import com.peco2282.obfaryn.bytecode.asm.InstructionEditor
import org.objectweb.asm.tree.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Random
import java.util.Base64
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/**
 * Adds self-contained integrity checks and signs the final JAR entry manifest.
 *
 * [inject] inserts a verifier call at eligible class initialization points. [seal] hashes the
 * finished archive and signs its entry list with SHA256withRSA; the private key is never embedded.
 * This detects changes to the file-backed JAR when verification runs, but does not protect a
 * replaced verifier or continuously monitor the process.
 */
@Suppress("SpellCheckingInspection")
class IntegrityProtection(privateKey: Path, publicKey: Path) {
  private val factory = KeyFactory.getInstance("RSA")
  private val secret = factory.generatePrivate(PKCS8EncodedKeySpec(readKey(privateKey)))
  private val public = factory.generatePublic(X509EncodedKeySpec(readKey(publicKey)))

  init {
    require((public as RSAKey).modulus.bitLength() >= 2048) { "Integrity RSA key must be at least 2048 bits" }
    val probe = byteArrayOf(1, 2, 3)
    require(Signature.getInstance("SHA256withRSA").run {
      initVerify(public); update(probe); verify(sign(probe))
    }) { "Integrity private/public keys do not match" }
  }

  /**
   * Adds verification calls and a public-key-only runtime helper before archive writing.
   *
   * When [keyBinding] is supplied the helper's name is fixed to the pre-allocated
   * [IntegrityKeyBindingSource.helperName] (so the key path can already reference it) and a no-arg
   * `keySeed()I` entry point is added that recomputes the archive digest over every entry except the
   * integrity metadata, this helper and the registered carrier classes. [bakeKeySeed] must then run
   * after the archive is written and before [seal].
   */
  fun inject(context: ObfuscationContext, excluded: Set<String>, random: Random,
    keyBinding: IntegrityKeyBindingSource? = null) {
    require(context.resources.keys.none { it == MANIFEST || it == SIGNATURE }) { "Input already contains integrity metadata" }
    // Names are final here; the carriers were registered before renaming replaced their nodes.
    val originalNames = (context as? ArchiveContext)?.originalClassNames.orEmpty()
    keyBinding?.rebind(context.classes.values) { originalNames[it] ?: it }
    // Carrier classes hold key material and are excluded from the digest, so they must not self-verify.
    val verifyExcluded = excluded + (keyBinding?.carrierClasses ?: emptySet())
    val targets = context.classes.values.filter { it.name !in verifyExcluded && it.name != "module-info" }
    require(targets.isNotEmpty()) { "Integrity verification requires at least one non-excluded class" }
    val original = "com/peco2282/obfaryn/core/integrity/IntegrityRuntime"
    val name: String
    if (keyBinding != null) {
      name = keyBinding.helperName
      require(!context.hasClass(name) && !context.hasResource("$name.class")) { "Integrity helper name collision: $name" }
    } else {
      var candidate: String
      do { candidate = "obfaryn/integrity/V" + java.lang.Long.toUnsignedString(random.nextLong(), 36) }
      while (context.hasClass(candidate) || context.hasResource("$candidate.class"))
      name = candidate
    }
    val helper = ClassNode()
    val runtime = javaClass.getResourceAsStream("/$original.class")
      ?: error("Missing integrity runtime resource: /$original.class")
    runtime.use {
      ClassReader(it).accept(ClassRemapper(helper, SimpleRemapper(original, name)), 0)
    }
    helper.version = Opcodes.V1_8
    if (keyBinding != null) addKeySeedGlue(helper, name, keyBinding.excludedEntryNames())
    for (node in targets) {
      val initializer = node.methods.firstOrNull { it.name == "<clinit>" } ?: MethodNode(
        Opcodes.ACC_STATIC, "<clinit>", "()V", null, null,
      ).also { it.instructions.add(InsnNode(Opcodes.RETURN)); node.methods.add(it) }
      InstructionEditor.prepend(initializer, InsnList().apply {
        add(LdcInsnNode(Type.getObjectType(node.name)))
        add(LdcInsnNode(Base64.getEncoder().encodeToString(public.encoded)))
        add(MethodInsnNode(Opcodes.INVOKESTATIC, name, "verify", "(Ljava/lang/Class;Ljava/lang/String;)V", false))
      })
    }
    context.putClass(helper)
  }

  /** Signs sorted, non-directory JAR entries and appends integrity metadata to [output]. */
  fun seal(output: Path, reproducible: Boolean) {
    val temporary = Files.createTempFile(output.toAbsolutePath().parent, "obfaryn-integrity-", ".jar")
    try {
      JarFile(output.toFile()).use { jar ->
        val entries = jar.entries().toList().filterNot { it.isDirectory }.sortedBy { it.name }
        require(entries.map { it.name }.distinct().size == entries.size) { "Duplicate JAR entries" }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { manifest ->
          manifest.writeInt(0x56424931)
          manifest.writeInt(entries.size)
          for (entry in entries) {
            manifest.writeUTF(entry.name)
            val digest = MessageDigest.getInstance("SHA-256")
            jar.getInputStream(entry).use { input ->
              val buffer = ByteArray(8192)
              while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            manifest.writeInt(32)
            manifest.write(digest.digest())
          }
        }
        JarOutputStream(Files.newOutputStream(temporary)).use { out ->
          val outputNames = entries.map { it.name } + listOf(MANIFEST, SIGNATURE)
          val written = entries.associateBy { it.name }
          for (name in manifestFirst(jarDirectoryNames(outputNames) + entries.map { it.name }) { it }) {
            val entry = written[name]
            out.putNextEntry(JarEntry(name).apply { if (reproducible) time = 0 else if (entry != null) time = entry.time })
            if (entry != null) jar.getInputStream(entry).use { it.copyTo(out) }
            out.closeEntry()
          }
          for ((name, data) in listOf(MANIFEST to bytes.toByteArray(), SIGNATURE to sign(bytes.toByteArray()))) {
            out.putNextEntry(JarEntry(name).apply { if (reproducible) time = 0 })
            out.write(data); out.closeEntry()
          }
        }
      }
      replacePreservingPermissions(temporary, output)
    } finally { Files.deleteIfExists(temporary) }
  }

  /**
   * Computes the build digest `D_build` from the written [output] (over the same entries the runtime
   * `keySeed()` digests: all non-directory entries except the integrity metadata, this helper and the
   * carriers), bakes `secret ^ D_build` into [keyBinding]'s carriers, and rewrites the carrier class
   * entries with the baked value. Run after the archive is written and before [seal].
   */
  fun bakeKeySeed(output: Path, keyBinding: IntegrityKeyBindingSource, reproducible: Boolean) {
    val excluded = keyBinding.excludedEntryNames().toSet() + setOf(MANIFEST, SIGNATURE)
    val dBuild = JarFile(output.toFile()).use { jar ->
      val written = jar.entries().toList().filterNot { it.isDirectory }.map { it.name }
      keyBinding.archivedEntryNames().firstOrNull { it !in written }?.let {
        error("Integrity key binding: carrier $it is missing from the written archive")
      }
      val names = written.filterNot { it in excluded }.sorted()
      var accumulator = 0
      val digest = MessageDigest.getInstance("SHA-256")
      for (entryName in names) {
        digest.reset()
        jar.getInputStream(jar.getJarEntry(entryName)).use { input ->
          val buffer = ByteArray(8192)
          while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        val hash = digest.digest()
        val contentInt = ((hash[0].toInt() and 0xFF) shl 24) or ((hash[1].toInt() and 0xFF) shl 16) or
          ((hash[2].toInt() and 0xFF) shl 8) or (hash[3].toInt() and 0xFF)
        accumulator = seedMix(accumulator, entryName.hashCode())
        accumulator = seedMix(accumulator, contentInt)
      }
      accumulator
    }
    keyBinding.bake(dBuild)
    val overrides = keyBinding.carrierClassNodes.associate { node ->
      "${node.name}.class" to ClassWriter(ClassWriter.COMPUTE_MAXS).also { node.accept(it) }.toByteArray()
    }
    if (overrides.isNotEmpty()) rewriteEntries(output, overrides, reproducible)
  }

  // Must stay bit-identical to IntegrityRuntime.seedMix so D_build == D_runtime.
  private fun seedMix(accumulator: Int, value: Int): Int = Integer.rotateLeft(accumulator xor value, 7) * -1640531527

  /**
   * Replaces [output] with [temporary], preserving [output]'s existing permissions. The temp file
   * comes from createTempFile (owner-only 0600), so a bare move would hand the sealed artifact 0600
   * instead of the perms JarWriter already gave [output]. POSIX only; a no-op elsewhere.
   */
  private fun replacePreservingPermissions(temporary: Path, output: Path) {
    val perms = runCatching { Files.getPosixFilePermissions(output) }.getOrNull()
    Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING)
    perms?.let { runCatching { Files.setPosixFilePermissions(output, it) } }
  }

  private fun rewriteEntries(output: Path, overrides: Map<String, ByteArray>, reproducible: Boolean) {
    val temporary = Files.createTempFile(output.toAbsolutePath().parent, "obfaryn-keyseed-", ".jar")
    try {
      JarFile(output.toFile()).use { jar ->
        JarOutputStream(Files.newOutputStream(temporary)).use { out ->
          for (entry in jar.entries()) {
            out.putNextEntry(JarEntry(entry.name).apply { time = if (reproducible) 0 else entry.time })
            if (!entry.isDirectory) {
              val replacement = overrides[entry.name]
              if (replacement != null) out.write(replacement)
              else jar.getInputStream(entry).use { it.copyTo(out) }
            }
            out.closeEntry()
          }
        }
      }
      replacePreservingPermissions(temporary, output)
    } finally { Files.deleteIfExists(temporary) }
  }

  private fun addKeySeedGlue(helper: ClassNode, name: String, excluded: List<String>) {
    val glue = MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC,
      "keySeed", "()I", null, null)
    val insns = glue.instructions
    insns.add(LdcInsnNode(Type.getObjectType(name)))
    insns.add(intConstant(excluded.size))
    insns.add(TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/String"))
    excluded.forEachIndexed { index, entry ->
      insns.add(InsnNode(Opcodes.DUP))
      insns.add(intConstant(index))
      insns.add(LdcInsnNode(entry))
      insns.add(InsnNode(Opcodes.AASTORE))
    }
    insns.add(MethodInsnNode(Opcodes.INVOKESTATIC, name, "keySeed", "(Ljava/lang/Class;[Ljava/lang/String;)I", false))
    insns.add(InsnNode(Opcodes.IRETURN))
    glue.maxStack = 5
    glue.maxLocals = 0
    helper.methods.add(glue)
  }

  private fun intConstant(value: Int): AbstractInsnNode = when (value) {
    in -1..5 -> InsnNode(Opcodes.ICONST_0 + value)
    in Byte.MIN_VALUE.toInt()..Byte.MAX_VALUE.toInt() -> IntInsnNode(Opcodes.BIPUSH, value)
    in Short.MIN_VALUE.toInt()..Short.MAX_VALUE.toInt() -> IntInsnNode(Opcodes.SIPUSH, value)
    else -> LdcInsnNode(value)
  }

  private fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withRSA").run {
    initSign(secret); update(data); sign()
  }

  private fun readKey(path: Path): ByteArray {
    val bytes = Files.readAllBytes(path)
    val text = bytes.toString(Charsets.US_ASCII)
    return if (text.startsWith("-----BEGIN")) Base64.getDecoder().decode(
      text.lineSequence().filterNot { it.startsWith("-----") }.joinToString("").filterNot(Char::isWhitespace),
    ) else bytes
  }

  companion object {
    const val MANIFEST = "META-INF/obfaryn/integrity.bin"
    const val SIGNATURE = "META-INF/obfaryn/integrity.sig"
  }
}
