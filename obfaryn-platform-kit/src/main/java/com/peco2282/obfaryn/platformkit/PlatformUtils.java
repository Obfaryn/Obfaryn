package com.peco2282.obfaryn.platformkit;

import com.peco2282.obfaryn.api.ObfuscationContext;
import com.peco2282.obfaryn.api.PlatformConfiguration;
import com.peco2282.obfaryn.api.PlatformContext;
import com.peco2282.obfaryn.api.transformer.MemberKey;
import com.peco2282.obfaryn.bytecode.BytecodeUtils;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;

/**
 * Java-friendly static facade over {@code obfaryn-platform-kit}'s Kotlin helpers, for platform
 * providers written in Java. Every method here simply forwards to the corresponding Kotlin
 * extension (annotation detection, reachability, name/descriptor conversion, keep/exclude actions
 * and supertype tests), so Java callers get the same behavior without Kotlin call-site syntax. The
 * Kotlin sources carry the authoritative, fuller documentation.
 *
 * <h2>Name forms</h2>
 * Many helpers come in two overload families:
 * <ul>
 *   <li><b>String form</b> — takes a class name in dotted ({@code org.bukkit.event.Listener}) or JVM
 *       internal ({@code org/bukkit/event/Listener}) form. Use this for a <em>target framework the
 *       provider deliberately does not depend on</em>, so its jar is never pulled onto the
 *       classpath.</li>
 *   <li><b>Reflection form</b> — takes a real {@link Class}/{@link Method}/{@link Field}/{@link
 *       Constructor}. Only usable when that type is actually loadable on the current classpath; it
 *       avoids hand-writing descriptors.</li>
 * </ul>
 *
 * <h2>Typical provider flow</h2>
 * A provider's {@code configure} usually (1) detects a framework's entrypoints with the detection
 * helpers, (2) keeps their names so the framework can still find them, then (3) protects them and
 * everything they call from body transformation such as virtualization:
 * <pre>{@code
 * // detect Bukkit @EventHandler methods on Listener classes
 * Set<MemberKey> handlers = new HashSet<>();
 * for (ClassNode owner : context.getClasses().values()) {
 *   if (!PlatformUtils.isSubtypeOf(context, owner.name, "org/bukkit/event/Listener")) continue;
 *   for (MethodNode m : owner.methods) {
 *     if (PlatformUtils.isAnnotatedWith(m, "org.bukkit.event.EventHandler")) {
 *       handlers.add(MemberKey.of(owner.name, m.name, m.desc));
 *     }
 *   }
 * }
 * // keep the callbacks, then keep them and their callees out of virtualization
 * handlers.forEach(h -> config.keepMethod(h.getOwner(), h.getName(), h.getDesc()));
 * PlatformUtils.methodCallClosure(context, handlers, node -> true)
 *     .forEach(h -> config.excludeMethodFromVirtualization(h.getOwner(), h.getName(), h.getDesc(), "hot"));
 * }</pre>
 *
 * This class is not instantiable; all members are {@code static}.
 */
@SuppressWarnings("unused")
public interface PlatformUtils {

	// ---------------------------------------------------------------------------------------------
	// Annotation detection (Annotations.kt)
	// ---------------------------------------------------------------------------------------------

	/**
	 * Returns whether {@code node} carries the annotation named {@code className}, looking at both
	 * runtime-visible and runtime-invisible annotations. {@code className} may be dotted
	 * ({@code org.bukkit.event.EventHandler}) or JVM internal form. Retention is not distinguished;
	 * {@code SOURCE}-retained annotations are already gone from the bytecode. Use this string form for
	 * a framework annotation the provider does not depend on.
	 *
	 * @param node      the method to inspect
	 * @param className the annotation's dotted or internal class name
	 * @return {@code true} if the method is annotated with it
   *
   * @deprecated Moved to {@link BytecodeUtils#isAnnotatedWith(MethodNode, String)}
	 */
  @Deprecated
	static boolean isAnnotatedWith(MethodNode node, String className) {
		return com.peco2282.obfaryn.bytecode.AnnotationsKt.isAnnotatedWith(node, className);
	}

	/**
	 * Class-level counterpart of {@link #isAnnotatedWith(MethodNode, String)}.
	 *
	 * @param node      the class to inspect
	 * @param className the annotation's dotted or internal class name
	 * @return {@code true} if the class is annotated with it
   *
   * @deprecated Moved to {@link BytecodeUtils#isAnnotatedWith(ClassNode, String)}
	 */
  @Deprecated
	static boolean isAnnotatedWith(ClassNode node, String className) {
		return BytecodeUtils.isAnnotatedWith(node, className);
	}

	/**
	 * Field-level counterpart of {@link #isAnnotatedWith(MethodNode, String)}.
	 *
	 * @param node      the field to inspect
	 * @param className the annotation's dotted or internal class name
	 * @return {@code true} if the field is annotated with it
   *
   * @deprecated Moved to {@link BytecodeUtils#isAnnotatedWith(FieldNode, String)}
	 */
  @Deprecated
	static boolean isAnnotatedWith(FieldNode node, String className) {
		return BytecodeUtils.isAnnotatedWith(node, className);
	}

	/**
	 * Reflection form of {@link #isAnnotatedWith(MethodNode, String)}: matches against the real
	 * annotation type instead of a hand-written name. Only usable when {@code annotation} is on the
	 * current classpath; a framework annotation the provider avoids depending on needs the
	 * string-based overload.
	 *
	 * @param node       the method to inspect
	 * @param annotation the annotation type
	 * @return {@code true} if the method is annotated with it
   *
   * @deprecated Moved to {@link BytecodeUtils#isAnnotatedWith(MethodNode, Class)}
	 */
  @Deprecated
	static boolean isAnnotatedWith(MethodNode node, Class<? extends Annotation> annotation) {
		return BytecodeUtils.isAnnotatedWith(node, annotation);
	}

	/**
	 * Class-level counterpart of {@link #isAnnotatedWith(MethodNode, Class)}.
	 *
	 * @param node       the class to inspect
	 * @param annotation the annotation type
	 * @return {@code true} if the class is annotated with it
   *
   * @deprecated Moved to {@link BytecodeUtils#isAnnotatedWith(ClassNode, Class)}
	 */
  @Deprecated
	static boolean isAnnotatedWith(ClassNode node, Class<? extends Annotation> annotation) {
		return BytecodeUtils.isAnnotatedWith(node, annotation);
	}

	/**
	 * Field-level counterpart of {@link #isAnnotatedWith(MethodNode, Class)}.
	 *
	 * @param node       the field to inspect
	 * @param annotation the annotation type
	 * @return {@code true} if the field is annotated with it
	 *
	 * @deprecated Moved to {@link BytecodeUtils#isAnnotatedWith(FieldNode, Class)}
	 */
  @Deprecated
	static boolean isAnnotatedWith(FieldNode node, Class<? extends Annotation> annotation) {
		return BytecodeUtils.isAnnotatedWith(node, annotation);
	}

	// ---------------------------------------------------------------------------------------------
	// Reachability (CallGraph.kt)
	// ---------------------------------------------------------------------------------------------

	/**
	 * Returns {@code seeds} plus every method transitively reachable from them by following
	 * {@code invoke*} instructions, restricted to methods declared on a class accepted by
	 * {@code scope}. Constructors and static initializers are traversed but never returned as targets
	 * in their own right. A seed outside {@code scope} or missing from this run is dropped silently
	 * rather than failing the call.
	 *
	 * <p>Typical use: start from methods classified as performance-sensitive (by name, annotation or
	 * supertype) and propagate that classification to their callees, so a hot callback's helpers are
	 * not virtualized out from under it.
	 *
	 * @param context the current run, supplying the class map to walk
	 * @param seeds   the starting methods
	 * @param scope   accepts the classes whose methods may be visited (return {@code true} for all)
	 * @return the closure: {@code seeds} (those present and in scope) plus their reachable callees
	 */
	static Set<MemberKey> methodCallClosure(PlatformContext context, Set<MemberKey> seeds, CallClosure scope) {
		return CallGraphKt.methodCallClosure(context, seeds, scope::apply);
	}

	/** Scope predicate for {@link #methodCallClosure}: decides whether a class's methods are walked. */
	interface CallClosure {
		/**
		 * @param key the class under consideration
		 * @return {@code true} to include this class's methods in the traversal
		 */
		boolean apply(ClassNode key);
	}

	// ---------------------------------------------------------------------------------------------
	// Names and descriptors (Descriptors.kt)
	// ---------------------------------------------------------------------------------------------

	/**
	 * JVM type descriptor for {@code clazz} (e.g. {@code Ljava/lang/String;}, {@code I},
	 * {@code [Ljava/lang/Object;}), computed from the real class. Only usable when the class is
	 * loadable on the current classpath.
	 *
	 * @param clazz the class
	 * @return its JVM type descriptor
   *
   * @deprecated Use {@link BytecodeUtils#getDescriptor(Class)} instead.
	 */
  @Deprecated
	static String getDescriptor(Class<?> clazz) {
		return BytecodeUtils.getDescriptor(clazz);
	}

	/**
	 * JVM internal name for {@code clazz} (e.g. {@code java/lang/String}).
	 *
	 * @param clazz the class
	 * @return its JVM internal name
   *
   * @deprecated Use {@link BytecodeUtils#getInternalName(Class)} instead.
	 */
  @Deprecated
	static String getInternalName(Class<?> clazz) {
		return BytecodeUtils.getInternalName(clazz);
	}

	/**
	 * JVM method descriptor matching {@code method}'s actual parameter and return types
	 * (e.g. {@code (Ljava/lang/String;I)V}).
	 *
	 * @param method the reflected method
	 * @return its JVM method descriptor
   *
   * @deprecated Use {@link BytecodeUtils#getDescriptor(Method)} instead.
	 */
  @Deprecated
	static String getDescriptor(Method method) {
		return BytecodeUtils.getDescriptor(method);
	}

	/**
	 * JVM method descriptor matching {@code constructor}'s actual parameter types (return type
	 * {@code V}).
	 *
	 * @param constructor the reflected constructor
	 * @return its JVM method descriptor
   *
   * @deprecated Use {@link BytecodeUtils#getDescriptor(Constructor)} instead.
	 */
  @Deprecated
	static String getDescriptor(Constructor<?> constructor) {
		return BytecodeUtils.getDescriptor(constructor);
	}

	/**
	 * This method's identity as a {@link MemberKey} (declaring class's internal name, name,
	 * descriptor). Only usable when the declaring class is on the current classpath.
	 *
	 * @param method the reflected method
	 * @return its member key
	 */
	static MemberKey getMemberKey(Method method) {
		return DescriptorsKt.getMemberKey(method);
	}

	/**
	 * This constructor's identity as a {@link MemberKey}, using the JVM constructor name
	 * {@code <init>}.
	 *
	 * @param field the reflected constructor
	 * @return its member key
	 */
	static MemberKey getMemberKey(Constructor<?> field) {
		return DescriptorsKt.getMemberKey(field);
	}

	/**
	 * This field's identity as a {@link MemberKey} (declaring class's internal name, name, the field
	 * type's descriptor).
	 *
	 * @param field the reflected field
	 * @return its member key
	 */
	static MemberKey getMemberKey(Field field) {
		return DescriptorsKt.getMemberKey(field);
	}

	/**
	 * Converts a dotted class name ({@code java.lang.Runnable}) to JVM internal form
	 * ({@code java/lang/Runnable}). An already-internal name passes through unchanged. Do not pass a
	 * descriptor ({@code Ljava/lang/Runnable;}) here.
	 *
	 * @param name a dotted or internal class name
	 * @return the JVM internal name
   *
   * @deprecated Use {@link BytecodeUtils#toInternalName(String)} instead.
	 */
  @Deprecated
	static String toInternalName(String name) {
		return BytecodeUtils.toInternalName(name);
	}

	/**
	 * JVM object type descriptor ({@code Lcom/example/Foo;}) for a class named in dotted or internal
	 * form. For a reflected {@link Class}, prefer {@link #getDescriptor(Class)}.
	 *
	 * @param name a dotted or internal class name
	 * @return its object descriptor
   *
   * @deprecated Use {@link BytecodeUtils#objectDescriptorOf(String)} instead.
	 */
  @Deprecated
	static String objectDescriptorOf(String name) {
		return BytecodeUtils.objectDescriptorOf(name);
	}

	// ---------------------------------------------------------------------------------------------
	// Keep / exclude actions (PlatformConfigurationExtensions.kt)
	// ---------------------------------------------------------------------------------------------

	/**
	 * Keeps {@code clazz} (name and members) via {@link PlatformConfiguration#keepClass}, using the
	 * real class instead of a hand-written name. Only usable when {@code clazz} is on the current
	 * classpath.
	 *
	 * @param configuration the configuration to add the rule to
	 * @param clazz         the class to keep
	 * @return {@code configuration}, for chaining
	 */
	static PlatformConfiguration keepClass(PlatformConfiguration configuration, Class<?> clazz) {
		return PlatformConfigurationExtensionsKt.keepClass(configuration, clazz);
	}

	/**
	 * Keeps only {@code clazz}'s name (its members may still be renamed/transformed), via
	 * {@link PlatformConfiguration#keepClassNameOnly}.
	 *
	 * @param configuration the configuration to add the rule to
	 * @param clazz         the class whose name to keep
	 * @return {@code configuration}, for chaining
	 */
	static PlatformConfiguration keepClassNameOnly(PlatformConfiguration configuration, Class<?> clazz) {
		return PlatformConfigurationExtensionsKt.keepClassNameOnly(configuration, clazz);
	}

	/**
	 * Keeps {@code method} via {@link PlatformConfiguration#keepMethod}, resolving its owner, name and
	 * descriptor from the reflected method. Only usable when the declaring class is on the current
	 * classpath.
	 *
	 * @param configuration the configuration to add the rule to
	 * @param method        the method to keep
	 * @return {@code configuration}, for chaining
	 */
	static PlatformConfiguration keepMethod(PlatformConfiguration configuration, Method method) {
		return PlatformConfigurationExtensionsKt.keepMethod(configuration, method);
	}

	/**
	 * Keeps {@code constructor} (as {@code <init>}) via {@link PlatformConfiguration#keepMethod}.
	 *
	 * @param configuration the configuration to add the rule to
	 * @param constructor   the constructor to keep
	 * @return {@code configuration}, for chaining
	 */
	static PlatformConfiguration keepConstructor(PlatformConfiguration configuration, Constructor<?> constructor) {
		return PlatformConfigurationExtensionsKt.keepConstructor(configuration, constructor);
	}

	/**
	 * Keeps {@code field} via {@link PlatformConfiguration#keepField}, resolving its owner and name
	 * from the reflected field.
	 *
	 * @param configuration the configuration to add the rule to
	 * @param field         the field to keep
	 * @return {@code configuration}, for chaining
	 */
	static PlatformConfiguration keepField(PlatformConfiguration configuration, Field field) {
		return PlatformConfigurationExtensionsKt.keepField(configuration, field);
	}

	/**
	 * Excludes {@code method} from method virtualization via
	 * {@link PlatformConfiguration#excludeMethodFromVirtualization}, resolving its owner, name and
	 * descriptor from the reflected method. {@code reason} is recorded for diagnostics/reports.
	 *
	 * @param configuration the configuration to add the rule to
	 * @param method        the method to leave un-virtualized
	 * @param reason        a short, human-readable justification for the report
	 * @return {@code configuration}, for chaining
	 */
	static PlatformConfiguration excludeMethodFromVirtualization(PlatformConfiguration configuration, Method method, String reason) {
		return PlatformConfigurationExtensionsKt.excludeMethodFromVirtualization(configuration, method, reason);
	}

	// ---------------------------------------------------------------------------------------------
	// Supertype tests (Subtyping.kt)
	// ---------------------------------------------------------------------------------------------

	/**
	 * Returns whether {@code name} is, extends or implements {@code superName}, walking superclasses
	 * and interfaces through {@code nodes}. Both names may be dotted or JVM internal form. A class
	 * absent from {@code nodes} (a dependency not loaded into the run) ends that branch of the walk
	 * rather than failing it, so a hierarchy crossing outside the application scope may under-report.
	 *
	 * @param nodes     the class map to walk, keyed by JVM internal name
	 * @param name      the candidate subtype's name
	 * @param superName the supertype's name
	 * @return {@code true} if {@code name} is or descends from {@code superName}
	 *
	 * @deprecated Moved to {@link BytecodeUtils#isSubtypeOf(Map, String, String)}
	 */
  @Deprecated
	static boolean isSubtypeOf(Map<String, ClassNode> nodes, String name, String superName) {
		return BytecodeUtils.isSubtypeOf(nodes, name, superName);
	}

	/**
	 * {@link #isSubtypeOf(Map, String, String)} using this platform context's class map.
	 *
	 * @param context   the current platform run
	 * @param name      the candidate subtype's name
	 * @param superName the supertype's name
	 * @return {@code true} if {@code name} is or descends from {@code superName}
	 */
	static boolean isSubtypeOf(PlatformContext context, String name, String superName) {
		return SubtypingKt.isSubtypeOf(context, name, superName);
	}

	/**
	 * {@link #isSubtypeOf(Map, String, String)} using this obfuscation context's class map.
	 *
	 * @param context   the current run
	 * @param name      the candidate subtype's name
	 * @param superName the supertype's name
	 * @return {@code true} if {@code name} is or descends from {@code superName}
	 */
	static boolean isSubtypeOf(ObfuscationContext context, String name, String superName) {
		return SubtypingKt.isSubtypeOf(context, name, superName);
	}

	/**
	 * Reflection form of {@link #isSubtypeOf(Map, String, String)}: the supertype is a real class
	 * instead of a name. Only usable when {@code superType} is on the current classpath.
	 *
	 * @param nodes     the class map to walk, keyed by JVM internal name
	 * @param name      the candidate subtype's name
	 * @param superType the supertype
	 * @return {@code true} if {@code name} is or descends from {@code superType}
   *
   * @deprecated Moved to {@link BytecodeUtils#isSubtypeOf(Map, String, Class)}
	 */
  @Deprecated
	static boolean isSubtypeOf(Map<String, ClassNode> nodes, String name, Class<?> superType) {
		return BytecodeUtils.isSubtypeOf(nodes, name, superType);
	}

	/**
	 * {@link #isSubtypeOf(Map, String, Class)} using this platform context's class map.
	 *
	 * @param context   the current platform run
	 * @param name      the candidate subtype's name
	 * @param superType the supertype
	 * @return {@code true} if {@code name} is or descends from {@code superType}
	 */
	static boolean isSubtypeOf(PlatformContext context, String name, Class<?> superType) {
		return SubtypingKt.isSubtypeOf(context, name, superType);
	}

	/**
	 * {@link #isSubtypeOf(Map, String, Class)} using this obfuscation context's class map.
	 *
	 * @param context   the current run
	 * @param name      the candidate subtype's name
	 * @param superType the supertype
	 * @return {@code true} if {@code name} is or descends from {@code superType}
	 */
	static boolean isSubtypeOf(ObfuscationContext context, String name, Class<?> superType) {
		return SubtypingKt.isSubtypeOf(context, name, superType);
	}
}
