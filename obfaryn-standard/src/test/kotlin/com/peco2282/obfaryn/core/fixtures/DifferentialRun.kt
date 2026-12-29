package com.peco2282.obfaryn.core.fixtures

import com.peco2282.obfaryn.core.ObfuscationConfig
import com.peco2282.obfaryn.core.Obfuscator
import org.junit.jupiter.api.Assertions.assertEquals
import org.objectweb.asm.tree.LookupSwitchInsnNode
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/** Compiles `app.Main`, runs its `static String run()` from the original and the obfuscated JAR and compares. */
object DifferentialRun {
  /** Returns the common result; fails when the obfuscated JAR (never seeing the original) differs. */
  fun java(dir: Path, config: ObfuscationConfig, sources: Map<String, String>, release: Int = 8): String {
    val input = compile(dir, sources, config.classpath, release)
    val output = dir.resolve("output.jar")
    val expected = run(input, config.classpath)
    Obfuscator(config).obfuscate(input, output)
    assertEquals(expected, run(output, config.classpath), "obfuscated behavior")
    return expected
  }

  fun compile(dir: Path, sources: Map<String, String>, classpath: List<Path> = emptyList(), release: Int = 8): Path {
    val classes = dir.resolve("classes")
    Files.createDirectories(classes)
    val files = sources.map { (name, source) ->
      dir.resolve("sources/$name.java").also { Files.createDirectories(it.parent); Files.write(it, source.toByteArray()) }
    }
    val annotations = Paths.get(com.peco2282.obfaryn.annotations.Protection::class.java.protectionDomain.codeSource.location.toURI())
    val args = listOf("--release", "$release", "-nowarn", "-classpath",
      (classpath + annotations).joinToString(java.io.File.pathSeparator), "-d", classes.toString()) + files.map(Path::toString)
    assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, *args.toTypedArray()))
    val jar = dir.resolve("input.jar")
    JarOutputStream(Files.newOutputStream(jar)).use { out ->
      Files.walk(classes).use { paths -> paths.filter { it.toString().endsWith(".class") }.sorted().forEach {
        out.putNextEntry(JarEntry(classes.relativize(it).toString().replace('\\', '/')))
        out.write(Files.readAllBytes(it)); out.closeEntry()
      } }
    }
    return jar
  }

  fun run(jar: Path, classpath: List<Path> = emptyList()): String =
    URLClassLoader((listOf(jar) + classpath).map { it.toUri().toURL() }.toTypedArray(),
      ClassLoader.getSystemClassLoader().parent).use { loader ->
      try {
        loader.loadClass("app.Main").getMethod("run").invoke(null) as String
      } catch (failure: InvocationTargetException) {
        throw AssertionError("app.Main.run() failed in ${jar.fileName}", failure.targetException)
      }
    }

  /** Methods of [owner] that contain the keyed dispatcher (a switch over 32-bit random states). */
  fun dispatchedMethods(jar: Path, owner: String): Set<String> =
    JavaJarFixture.classes(jar).single { it.name == owner }.methods.filter { method ->
      method.instructions.any { insn -> insn is LookupSwitchInsnNode && insn.keys.any { it !in -0xFFFF..0xFFFF } }
    }.mapTo(sortedSetOf()) { it.name }
}
