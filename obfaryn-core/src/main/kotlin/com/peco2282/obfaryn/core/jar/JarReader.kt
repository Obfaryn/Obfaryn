package com.peco2282.obfaryn.core.jar

import com.peco2282.obfaryn.core.context.ObfuscationContext
import com.peco2282.obfaryn.api.context.ResourceEntry
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode

import java.nio.file.Path
import java.util.jar.JarFile


/**
 * Loads a JAR into ASM class nodes and untouched resource bytes.
 *
 * Multi-release class entries remain resources at their original paths; Obfuscator checks
 * whether those bytes can safely be preserved when application classes are renamed.
 */
class JarReader {
  /**
   * Reads non-directory entries in path order, expanding ASM frames for base class entries.
   * Class keys come from the bytecode's internal name, not the ZIP entry path; two entries
   * defining the same class are rejected. So is a class stored below another root, such as
   * `BOOT-INF/classes/` or `WEB-INF/classes/`: only the internal name survives a round trip, so the
   * writer would move that class to the archive root. Libraries nested in `BOOT-INF/lib/` or
   * `WEB-INF/lib/` are rejected too, because their classes would silently stay untransformed.
   * Resource bytes and paths, including manifests and signatures, are retained without
   * interpretation. The archive is closed before returning.
   *
   * @throws IllegalArgumentException If duplicate class definitions, a nested class root or a nested
   *   library are encountered.
   */
  fun read(path: Path): ObfuscationContext {
    val classes = linkedMapOf<String, ClassNode>()
    val resources = linkedMapOf<String, ResourceEntry>()

    JarFile(path.toFile()).use { jar ->
      val entries = jar.entries().asSequence().filterNot { it.isDirectory }.sortedBy { it.name }.toList()

      for (entry in entries) {
        require(!NESTED_LIBRARY.matches(entry.name)) {
          "Unsupported archive layout: ${entry.name} is a nested library, whose classes would not be transformed." +
            PACKAGED_APPLICATION_HINT
        }

        val data = jar.getInputStream(entry).use { input ->
          input.readBytes()
        }

        // Versioned definitions require separate handling; keep their exact path and bytes.
        // Obfuscator rejects a versioned class that could refer to renamed application code.
        if (entry.name.endsWith(".class") && !entry.name.startsWith("META-INF/versions/")) {
          val reader = ClassReader(data)
          requireArchiveRoot(entry.name, reader.className)

          val node = ClassNode()

          reader.accept(
            node,
            ClassReader.EXPAND_FRAMES,
          )

          require(classes.putIfAbsent(node.name, node) == null) { "Duplicate class: ${node.name}" }
        } else {
          resources[entry.name] = ResourceEntry(
            name = entry.name,
            data = data,
          )
        }
      }
    }

    return ObfuscationContext(
      classes = classes,
      resources = resources,
    )
  }

  private fun requireArchiveRoot(entryName: String, className: String) {
    val classPath = "$className.class"
    require(!entryName.endsWith("/$classPath")) {
      "Unsupported archive layout: $entryName stores class $className under " +
        "'${entryName.removeSuffix(classPath)}' instead of the archive root." +
        if (entryName.startsWith("BOOT-INF/") || entryName.startsWith("WEB-INF/")) PACKAGED_APPLICATION_HINT else ""
    }
  }

  private companion object {
    val NESTED_LIBRARY = Regex("(BOOT-INF/lib|WEB-INF/lib(-provided)?)/.+\\.jar")
    const val PACKAGED_APPLICATION_HINT = " Executable Spring Boot JARs and WARs cannot be transformed directly; " +
      "obfuscate the plain application JAR first, then package the result."
  }
}
