package com.peco2282.obfaryn.platform.paper

import com.peco2282.obfaryn.api.*
import com.peco2282.obfaryn.api.transformer.MemberKey
import com.peco2282.obfaryn.bytecode.isAnnotatedWith
import com.peco2282.obfaryn.api.platform.isSubtypeOf
import com.peco2282.obfaryn.api.platform.methodCallClosure
import com.peco2282.obfaryn.bytecode.toInternalName
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode

class PaperPlatform(override val metadata: PlatformMetadata) : Platform {
  override fun extensions(): Collection<PlatformExtension> = listOf(PaperCacheContributor())

  override fun detect(context: PlatformContext): PlatformDetection = when {
    context.resources.containsKey("paper-plugin.yml") ->
      DefaultPlatformDetection(100, listOf("paper-plugin.yml found"))

    context.resources.containsKey("plugin.yml") ->
      DefaultPlatformDetection(80, listOf("plugin.yml found"))

    else -> DefaultPlatformDetection(0)
  }

  override fun entrypoints(context: PlatformContext, options: PlatformOptions): Set<String> = buildSet {
    for (path in listOf("plugin.yml", "paper-plugin.yml")) {
      val data = context.resources[path]?.data ?: continue
      val yaml = data.toString(Charsets.UTF_8)
      for (line in yaml.lineSequence()) {
        val match = Regex("^(main|bootstrapper|loader):\\s*['\"]?([^\\s#'\"]+)").find(line) ?: continue
        add(match.groupValues[2].toInternalName())
      }
    }
  }

  override fun configure(context: PlatformContext, options: PlatformOptions, target: PlatformConfiguration) {
    for (path in listOf("plugin.yml", "paper-plugin.yml")) if (path in context.resources) target.keepResource(path)
    entrypoints(context, options).forEach(target::keepClassNameOnly)
    configurePerformanceSensitiveMethods(context, options, target)
    configureConfigurationSerializable(context, options, target)
    configureEventHandlerLists(context, options, target)
  }

  /**
   * Preserves the reflective `getHandlerList()` contract of custom Bukkit events. Bukkit registers
   * and unregisters an event by invoking a `public static getHandlerList()` on the event class (or
   * the nearest ancestor that declares it) found by exact name, so renaming it breaks registration.
   * The instance `getHandlers()` override is kept automatically because it overrides the external
   * `Event` method; only the static accessor is at risk. Scoped to the plugin's own classes.
   */
  private fun configureEventHandlerLists(
    context: PlatformContext,
    options: PlatformOptions,
    config: PlatformConfiguration,
  ) {
    if (!options.boolean("keep-event-handler-list", true)) return
    val inScope = applicationScope(context, options)
    for (owner in context.classes.values.filter(inScope)) {
      if (!context.isSubtypeOf(owner.name, "org.bukkit.event.Event")) continue
      for (method in owner.methods) {
        if ((method.access and Opcodes.ACC_STATIC) != 0 && method.name == "getHandlerList" &&
          Type.getArgumentTypes(method.desc).isEmpty()) {
          config.keepMethod(owner.name, method.name, method.desc)
        }
      }
    }
  }

  /**
   * Classes rooted under an entrypoint's package (the plugin's own code). When no entrypoint is
   * known the whole input is in scope. Shaded third-party packages fall outside, so platform keep
   * rules do not reach into bundled libraries unless they share the plugin's root package.
   */
  private fun applicationScope(context: PlatformContext, options: PlatformOptions): (ClassNode) -> Boolean {
    val applicationRoots = entrypoints(context, options)
      .mapNotNull { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) }.distinct()
    return { owner ->
      applicationRoots.isEmpty() || applicationRoots.any { owner.name == it || owner.name.startsWith("$it/") }
    }
  }

  /**
   * Preserves Bukkit's reflective `ConfigurationSerializable` contract. Bukkit deserializes a
   * registered serializable type by calling a `public static deserialize(Map)` or `valueOf(Map)`
   * method found by exact name, so renaming it breaks YAML loading; those methods are kept by name.
   * A type registered without an explicit `@SerializableAs` alias is stored under its own class
   * name, so its class name is kept too (an aliased type may still be renamed). Field names carry
   * no meaning for serialization (the map keys are literals), so members other than the
   * deserialize/valueOf methods stay renameable. Scoped to the plugin's own classes.
   */
  private fun configureConfigurationSerializable(
    context: PlatformContext,
    options: PlatformOptions,
    config: PlatformConfiguration,
  ) {
    if (!options.boolean("keep-configuration-serializable", true)) return
    val inScope = applicationScope(context, options)
    for (owner in context.classes.values.filter(inScope)) {
      if (!context.isSubtypeOf(owner.name, "org.bukkit.configuration.serialization.ConfigurationSerializable")) continue
      val deserializers = owner.methods.filter { method ->
        (method.access and Opcodes.ACC_STATIC) != 0 &&
          (method.name == "deserialize" || method.name == "valueOf") &&
          method.desc.startsWith("(Ljava/util/Map;)")
      }
      // The (Map) constructor form needs no *method* name kept, but every un-aliased form still
      // stores the class name as the `==` type token, so the class name must be kept even when
      // there is no deserialize/valueOf method. Only the method-name keep is conditional.
      deserializers.forEach { config.keepMethod(owner.name, it.name, it.desc) }
      // No @SerializableAs alias means the stored type token is the class name itself.
      if (!owner.isAnnotatedWith("org.bukkit.configuration.serialization.SerializableAs")) {
        config.keepClassNameOnly(owner.name)
      }
    }
  }

  private fun configurePerformanceSensitiveMethods(
    context: PlatformContext,
    options: PlatformOptions,
    config: PlatformConfiguration,
  ) {
    if (!options.boolean("virtualization-protect-hot-paths", true)) return

    val entrypoints = entrypoints(context, options)
    val inScope = applicationScope(context, options)

    val reasons = linkedMapOf<MemberKey, String>()
    for (owner in context.classes.values.filter(inScope)) for (method in owner.methods) {
      val key = MemberKey(owner.name, method.name, method.desc)
      val reason = when {
        method.isAnnotatedWith("org.bukkit.event.EventHandler") -> "paper event callback"
        key.desc == "()V" && key.name == "run" &&
          (context.isSubtypeOf(key.owner, "org.bukkit.scheduler.BukkitRunnable") ||
            context.isSubtypeOf<Runnable>(key.owner)) -> "paper scheduled callback"

        key.owner in entrypoints && context.isSubtypeOf(key.owner, "org.bukkit.plugin.java.JavaPlugin") &&
          key.desc == "()V" && key.name in setOf("onLoad", "onEnable", "onDisable") ->
          "paper plugin lifecycle"

        else -> null
      }
      if (reason != null) reasons[key] = reason
    }

    for (method in context.methodCallClosure(reasons.keys, inScope)) {
      config.excludeMethodFromVirtualization(
        method.owner, method.name, method.desc,
        reasons[method] ?: "paper hot callback dependency",
      )
    }
  }
}
