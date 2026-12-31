package com.peco2282.obfaryn.platform.springboot

import com.peco2282.obfaryn.api.DefaultPlatformDetection
import com.peco2282.obfaryn.api.Platform
import com.peco2282.obfaryn.api.PlatformConfiguration
import com.peco2282.obfaryn.api.PlatformContext
import com.peco2282.obfaryn.api.PlatformDetection
import com.peco2282.obfaryn.api.PlatformMetadata
import com.peco2282.obfaryn.api.PlatformOptions
import com.peco2282.obfaryn.api.transformer.MemberKey
import com.peco2282.obfaryn.bytecode.isAnnotatedWith
import com.peco2282.obfaryn.api.platform.methodCallClosure
import com.peco2282.obfaryn.bytecode.toInternalName
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import java.util.jar.Manifest

/**
 * Obfuscation support for Spring Boot applications.
 *
 * Detection and entrypoint discovery work from the compiled classes and `META-INF/MANIFEST.MF`
 * alone, so this platform does not need the actual Spring Boot/Framework jars on the classpath
 * and does not unpack a Spring Boot executable jar's nested `BOOT-INF/classes`/`BOOT-INF/lib`
 * layout, which the host rejects; obfuscate the plain (non-fat) jar and package the result.
 */
class SpringBootPlatform(override val metadata: PlatformMetadata) : Platform {
  override fun detect(context: PlatformContext): PlatformDetection = when {
    context.classes.values.any { it.isAnnotatedWith(SPRING_BOOT_APPLICATION) } ->
      DefaultPlatformDetection(100, listOf("@SpringBootApplication class found"))

    startClass(context) != null ->
      DefaultPlatformDetection(60, listOf("MANIFEST.MF Start-Class found"))

    else -> DefaultPlatformDetection(0)
  }

  override fun entrypoints(context: PlatformContext, options: PlatformOptions): Set<String> = buildSet {
    context.classes.values.filter { it.isAnnotatedWith(SPRING_BOOT_APPLICATION) }.forEach { add(it.name) }
    startClass(context)?.let { add(it.toInternalName()) }
  }

  override fun configure(context: PlatformContext, options: PlatformOptions, target: PlatformConfiguration) {
    entrypoints(context, options).forEach(target::keepClassNameOnly)
    configureConfigurationProperties(context, target)
    configureBeanMethods(context, options, target)
    configurePerformanceSensitiveMethods(context, options, target)
  }

  /**
   * Classes rooted under an entrypoint's package (the application's own code). When no entrypoint is
   * known the whole input is in scope. Auto-configuration and other third-party classes live outside
   * the application's root package and so are not renamed; keep rules do not need to reach them.
   */
  private fun applicationScope(context: PlatformContext, options: PlatformOptions): (ClassNode) -> Boolean {
    val applicationRoots = entrypoints(context, options)
      .mapNotNull { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) }.distinct()
    return { owner ->
      applicationRoots.isEmpty() || applicationRoots.any { owner.name == it || owner.name.startsWith("$it/") }
    }
  }

  /**
   * Keeps the names of `@Bean` factory methods in the application's own classes. A `@Bean` method's
   * name is the default id of the bean it produces, so renaming it changes that id and breaks any
   * name-based lookup (`@Qualifier`, `getBean(String)`, `@DependsOn`, SpEL `@beanName`). The names
   * are kept whether or not the annotation also sets an explicit name, since reading the intended id
   * out of every reference is undecidable here; keeping a few factory-method names costs little
   * obfuscation. Scoped to the application's packages (third-party auto-config is not renamed).
   */
  private fun configureBeanMethods(context: PlatformContext, options: PlatformOptions, config: PlatformConfiguration) {
    if (!options.boolean("keep-bean-method-names", true)) return
    val inScope = applicationScope(context, options)
    for (owner in context.classes.values.filter(inScope))
      for (method in owner.methods)
        if (method.isAnnotatedWith(BEAN)) config.keepMethod(owner.name, method.name, method.desc)
  }

  private fun configureConfigurationProperties(context: PlatformContext, target: PlatformConfiguration) {
    for (owner in context.classes.values) {
      if (owner.isAnnotatedWith(CONFIGURATION_PROPERTIES)) {
        target.keepClassNameAndPublicMembers(owner.name)
      }
      for (method in owner.methods.filter { it.isAnnotatedWith(CONFIGURATION_PROPERTIES) }) {
        target.keepMethod(owner.name, method.name, method.desc)
        val result = Type.getReturnType(method.desc)
        if (result.sort == Type.OBJECT && result.internalName in context.classes) {
          target.keepClassNameAndPublicMembers(result.internalName)
        }
      }
    }
  }

  private fun startClass(context: PlatformContext): String? =
    context.resources["META-INF/MANIFEST.MF"]?.let { Manifest(it.data.inputStream()).mainAttributes.getValue("Start-Class") }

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
        method.isAnnotatedWith(SCHEDULED) -> "spring scheduled task"
        method.isAnnotatedWith(EVENT_LISTENER) -> "spring event listener"
        method.isAnnotatedWith(ASYNC) -> "spring async method"
        key.owner in entrypoints && key.name == "main" && key.desc == "([Ljava/lang/String;)V" ->
          "spring boot application entrypoint"

        else -> null
      }
      if (reason != null) reasons[key] = reason
    }

    for (method in context.methodCallClosure(reasons.keys, inScope)) {
      config.excludeMethodFromVirtualization(
        method.owner, method.name, method.desc,
        reasons[method] ?: "spring hot callback dependency",
      )
    }
  }

  private companion object {
    const val SPRING_BOOT_APPLICATION = "org.springframework.boot.autoconfigure.SpringBootApplication"
    const val SCHEDULED = "org.springframework.scheduling.annotation.Scheduled"
    const val EVENT_LISTENER = "org.springframework.context.event.EventListener"
    const val ASYNC = "org.springframework.scheduling.annotation.Async"
    const val CONFIGURATION_PROPERTIES = "org.springframework.boot.context.properties.ConfigurationProperties"
    const val BEAN = "org.springframework.context.annotation.Bean"
  }
}
