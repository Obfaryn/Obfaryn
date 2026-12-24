package com.peco2282.obfaryn.platform.paper

import com.peco2282.obfaryn.api.MapPlatformOptions
import com.peco2282.obfaryn.api.PlatformContext
import com.peco2282.obfaryn.api.context.ResourceEntry
import com.peco2282.obfaryn.core.ObfuscationConfig
import com.peco2282.obfaryn.core.Obfuscator
import com.peco2282.obfaryn.core.keep.KeepRules
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

class PaperPlatformTest {
  @TempDir
  lateinit var dir: Path
  private val platform = PaperPlatformProvider().create()

  private fun context(vararg entries: ResourceEntry) = object : PlatformContext {
    override val classes = emptyMap<String, ClassNode>()
    override val resources = entries.associateBy { it.name }
  }

  @Test
  fun providerAndImplementationShareMetadata() {
    val provider = PaperPlatformProvider()
    assertEquals("paper", provider.metadata.id)
    assertTrue(provider.metadata.description.isNotBlank())
    assertSame(provider.metadata, provider.create().metadata)
  }

  @Test
  fun detectsDescriptorsAndOnlyUsesTopLevelEntrypoints() {
    assertEquals(100, platform.detect(context(ResourceEntry("paper-plugin.yml", byteArrayOf()))).confidence)
    assertEquals(80, platform.detect(context(ResourceEntry("plugin.yml", byteArrayOf()))).confidence)
    assertFalse(platform.detect(context()).detected)
    val context = context(
      ResourceEntry(
        "paper-plugin.yml", """
      main: 'sample.Main' # entrypoint
      bootstrapper: sample.Bootstrap
      loader: "sample.Loader"
      dependencies:
        main: not.an.Entrypoint
    """.trimIndent().toByteArray()
      )
    )
    assertEquals(
      setOf("sample/Main", "sample/Bootstrap", "sample/Loader"),
      platform.entrypoints(context, MapPlatformOptions())
    )
    val keep = KeepRules()
    platform.configure(context, MapPlatformOptions(), keep)
    assertTrue(keep.resource("paper-plugin.yml"))
    assertTrue(keep.className("sample/Main"))
    assertFalse(keep.method("sample/Main", "privateHelper", "()V"))
  }

  @Test
  fun excludesHotCallbacksAndTheirApplicationDependenciesFromVirtualization() {
    fun method(access: Int, name: String, descriptor: String, call: Triple<String, String, String>? = null) =
      MethodNode(access, name, descriptor, null, null).apply {
        call?.let { instructions.add(MethodInsnNode(Opcodes.INVOKESTATIC, it.first, it.second, it.third, false)) }
        instructions.add(
          InsnNode(
            when (Type.getReturnType(descriptor).sort) {
              Type.VOID -> Opcodes.RETURN
              Type.OBJECT, Type.ARRAY -> Opcodes.ARETURN
              else -> Opcodes.IRETURN
            }
          )
        )
      }

    val task = ClassNode().apply {
      version = Opcodes.V17; access = Opcodes.ACC_PUBLIC; name = "sample/TickTask"
      superName = "org/bukkit/scheduler/BukkitRunnable"
      methods.add(method(Opcodes.ACC_PUBLIC, "run", "()V", Triple(name, "hot", "()V")))
      methods.add(method(Opcodes.ACC_STATIC, "hot", "()V", Triple(name, "deep", "()V")))
      methods.add(method(Opcodes.ACC_STATIC, "deep", "()V"))
      methods.add(method(Opcodes.ACC_PUBLIC, "getTickKey", "()Ljava/lang/String;"))
    }
    val ticker = ClassNode().apply {
      version = Opcodes.V17; access = Opcodes.ACC_PUBLIC; name = "sample/Ticker"; superName = "java/lang/Object"
      methods.add(method(Opcodes.ACC_PRIVATE, "tick", "()V"))
      methods.add(method(Opcodes.ACC_PRIVATE, "onTick", "()V"))
    }
    val listener = ClassNode().apply {
      version = Opcodes.V17; access = Opcodes.ACC_PUBLIC; name = "sample/Listener"; superName = "java/lang/Object"
      methods.add(method(Opcodes.ACC_PUBLIC, "onMove", "(Ljava/lang/Object;)V").apply {
        visibleAnnotations = mutableListOf(AnnotationNode("Lorg/bukkit/event/EventHandler;"))
      })
    }
    val plugin = ClassNode().apply {
      version = Opcodes.V17; access = Opcodes.ACC_PUBLIC; name = "sample/Main"; superName = "org/bukkit/plugin/java/JavaPlugin"
      methods.add(method(Opcodes.ACC_PUBLIC, "onEnable", "()V"))
    }
    val context = object : PlatformContext {
      override val classes = listOf(task, ticker, listener, plugin).associateBy { it.name }
      override val resources = mapOf("plugin.yml" to ResourceEntry("plugin.yml", "main: sample.Main".toByteArray()))
    }
    val keep = KeepRules()
    platform.configure(context, MapPlatformOptions(), keep)
    val excluded = keep.virtualizationExclusions()
    assertEquals("paper scheduled callback", excluded["sample/TickTask.run()V"])
    assertEquals("paper hot callback dependency", excluded["sample/TickTask.hot()V"])
    assertEquals("paper hot callback dependency", excluded["sample/TickTask.deep()V"])
    assertFalse("sample/Ticker.tick()V" in excluded)
    assertFalse("sample/Ticker.onTick()V" in excluded)
    assertEquals("paper event callback", excluded["sample/Listener.onMove(Ljava/lang/Object;)V"])
    assertEquals("paper plugin lifecycle", excluded["sample/Main.onEnable()V"])
    assertFalse("sample/TickTask.getTickKey()Ljava/lang/String;" in excluded)
    val coverageFirst = KeepRules()
    platform.configure(context, MapPlatformOptions(mapOf("virtualization-protect-hot-paths" to "false")), coverageFirst)
    assertTrue(coverageFirst.virtualizationExclusions().isEmpty())
    assertTrue(coverageFirst.className("sample/Main"))
    assertTrue(coverageFirst.resource("plugin.yml"))
    assertThrows(IllegalStateException::class.java) {
      platform.configure(context, MapPlatformOptions(mapOf("virtualization-protect-hot-paths" to "invalid")), KeepRules())
    }
  }

  @Test
  fun keepsConfigurationSerializableReflectiveContract() {
    val serializable = "org/bukkit/configuration/serialization/ConfigurationSerializable"
    fun serializableClass(name: String, deserializer: Pair<String, String>?, aliased: Boolean) =
      ClassNode().apply {
        version = Opcodes.V17; access = Opcodes.ACC_PUBLIC; this.name = name
        superName = "java/lang/Object"; interfaces = mutableListOf(serializable)
        if (aliased) visibleAnnotations =
          mutableListOf(AnnotationNode("Lorg/bukkit/configuration/serialization/SerializableAs;"))
        methods.add(MethodNode(Opcodes.ACC_PUBLIC, "serialize", "()Ljava/util/Map;", null, null))
        methods.add(MethodNode(Opcodes.ACC_PRIVATE, "value", "()I", null, null))
        deserializer?.let { (m, desc) -> methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, m, desc, null, null)) }
      }

    val region = serializableClass("sample/Region", "deserialize" to "(Ljava/util/Map;)Lsample/Region;", aliased = false)
    val vec = serializableClass("sample/Vec", "valueOf" to "(Ljava/util/Map;)Lsample/Vec;", aliased = true)
    val ctorOnly = serializableClass("sample/CtorOnly", null, aliased = false).apply {
      methods.add(MethodNode(Opcodes.ACC_PUBLIC, "<init>", "(Ljava/util/Map;)V", null, null))
    }
    val plain = ClassNode().apply {
      version = Opcodes.V17; access = Opcodes.ACC_PUBLIC; name = "sample/Plain"; superName = "java/lang/Object"
      methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "deserialize", "(Ljava/util/Map;)Lsample/Plain;", null, null))
    }
    val context = object : PlatformContext {
      override val classes = listOf(region, vec, ctorOnly, plain).associateBy { it.name }
      override val resources = mapOf("plugin.yml" to ResourceEntry("plugin.yml", "main: sample.Main".toByteArray()))
    }
    val keep = KeepRules()
    platform.configure(context, MapPlatformOptions(), keep)

    // Un-aliased type: reflective deserializer name and class name both kept; other members renameable.
    assertTrue(keep.method("sample/Region", "deserialize", "(Ljava/util/Map;)Lsample/Region;"))
    assertTrue(keep.className("sample/Region"))
    assertFalse(keep.method("sample/Region", "value", "()I"))
    // Aliased type: deserializer kept, but the class name may still be renamed.
    assertTrue(keep.method("sample/Vec", "valueOf", "(Ljava/util/Map;)Lsample/Vec;"))
    assertFalse(keep.className("sample/Vec"))
    // The (Map) constructor form needs no deserialize/valueOf method kept, but an un-aliased
    // ConfigurationSerializable still stores its class name as the `==` type token, so the class
    // name is kept (members other than the name stay renameable). A non-serializable class is untouched.
    assertTrue(keep.className("sample/CtorOnly"))
    assertFalse(keep.method("sample/CtorOnly", "value", "()I"))
    assertFalse(keep.className("sample/Plain"))
    assertFalse(keep.method("sample/Plain", "deserialize", "(Ljava/util/Map;)Lsample/Plain;"))

    // Opt-out leaves the serializable contract unprotected.
    val off = KeepRules()
    platform.configure(context, MapPlatformOptions(mapOf("keep-configuration-serializable" to "false")), off)
    assertFalse(off.method("sample/Region", "deserialize", "(Ljava/util/Map;)Lsample/Region;"))
    assertFalse(off.className("sample/Region"))
  }

  @Test
  fun keepsCustomEventGetHandlerListAccessor() {
    fun eventClass(name: String, superName: String, withAccessor: Boolean) = ClassNode().apply {
      version = Opcodes.V17; access = Opcodes.ACC_PUBLIC; this.name = name; this.superName = superName
      methods.add(MethodNode(Opcodes.ACC_PUBLIC, "getHandlers", "()Lorg/bukkit/event/HandlerList;", null, null))
      if (withAccessor) methods.add(
        MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "getHandlerList", "()Lorg/bukkit/event/HandlerList;", null, null)
      )
    }
    // Direct event, an event subclass whose accessor lives on its parent, and a non-event class.
    val base = eventClass("sample/BaseEvent", "org/bukkit/event/Event", withAccessor = true)
    val child = eventClass("sample/ChildEvent", "sample/BaseEvent", withAccessor = false)
    val plain = ClassNode().apply {
      version = Opcodes.V17; access = Opcodes.ACC_PUBLIC; name = "sample/NotAnEvent"; superName = "java/lang/Object"
      methods.add(MethodNode(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "getHandlerList", "()Lorg/bukkit/event/HandlerList;", null, null))
    }
    val context = object : PlatformContext {
      override val classes = listOf(base, child, plain).associateBy { it.name }
      override val resources = mapOf("plugin.yml" to ResourceEntry("plugin.yml", "main: sample.Main".toByteArray()))
    }
    val keep = KeepRules()
    platform.configure(context, MapPlatformOptions(), keep)
    assertTrue(keep.method("sample/BaseEvent", "getHandlerList", "()Lorg/bukkit/event/HandlerList;"))
    // The instance override is not kept by this rule (rename handles external overrides itself).
    assertFalse(keep.method("sample/BaseEvent", "getHandlers", "()Lorg/bukkit/event/HandlerList;"))
    // A non-event class with a same-named static method is untouched.
    assertFalse(keep.method("sample/NotAnEvent", "getHandlerList", "()Lorg/bukkit/event/HandlerList;"))

    val off = KeepRules()
    platform.configure(context, MapPlatformOptions(mapOf("keep-event-handler-list" to "false")), off)
    assertFalse(off.method("sample/BaseEvent", "getHandlerList", "()Lorg/bukkit/event/HandlerList;"))
  }

  @Test
  fun serviceProviderIsAppliedDuringRealObfuscation() {
    val input = dir.resolve("paper.jar")
    JarOutputStream(Files.newOutputStream(input)).use { jar ->
      for (name in listOf("sample/Main", "sample/Bootstrap", "sample/Helper")) {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        writer.visitEnd()
        jar.putNextEntry(JarEntry("$name.class")); jar.write(writer.toByteArray()); jar.closeEntry()
      }
      jar.putNextEntry(JarEntry("paper-plugin.yml"))
      jar.write("name: Test\nmain: sample.Main\nbootstrapper: sample.Bootstrap\n".toByteArray())
      jar.closeEntry()
    }
    val output = dir.resolve("paper-obfuscated.jar")
    val result = Obfuscator(
      ObfuscationConfig(
        platform = "paper", seed = 19,
        stringEncryption = false, numberObfuscation = false, renameMethods = false, renameFields = false
      )
    )
      .obfuscate(input, output)
    assertEquals("paper", result.platform)
    JarFile(output.toFile()).use { jar ->
      assertNotNull(jar.getJarEntry("sample/Main.class"))
      assertNotNull(jar.getJarEntry("sample/Bootstrap.class"))
      assertNotNull(jar.getJarEntry("paper-plugin.yml"))
      assertNull(jar.getJarEntry("sample/Helper.class"))
    }
  }
}
