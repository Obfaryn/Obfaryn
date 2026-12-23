package com.peco2282.obfaryn.bytecode;

import com.peco2282.obfaryn.bytecode.asm.InstructionBuilder;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Map;

@SuppressWarnings("unused")
public interface BytecodeUtils {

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
   */
  static boolean isAnnotatedWith(MethodNode node, String className) {
    return AnnotationsKt.isAnnotatedWith(node, className);
  }

  /**
   * Class-level counterpart of {@link #isAnnotatedWith(MethodNode, String)}.
   *
   * @param node      the class to inspect
   * @param className the annotation's dotted or internal class name
   * @return {@code true} if the class is annotated with it
   */
  static boolean isAnnotatedWith(ClassNode node, String className) {
    return AnnotationsKt.isAnnotatedWith(node, className);
  }

  /**
   * Field-level counterpart of {@link #isAnnotatedWith(MethodNode, String)}.
   *
   * @param node      the field to inspect
   * @param className the annotation's dotted or internal class name
   * @return {@code true} if the field is annotated with it
   */
  static boolean isAnnotatedWith(FieldNode node, String className) {
    return AnnotationsKt.isAnnotatedWith(node, className);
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
   */
  static boolean isAnnotatedWith(MethodNode node, Class<? extends Annotation> annotation) {
    return AnnotationsKt.isAnnotatedWith(node, annotation);
  }

  /**
   * Class-level counterpart of {@link #isAnnotatedWith(MethodNode, Class)}.
   *
   * @param node       the class to inspect
   * @param annotation the annotation type
   * @return {@code true} if the class is annotated with it
   */
  static boolean isAnnotatedWith(ClassNode node, Class<? extends Annotation> annotation) {
    return AnnotationsKt.isAnnotatedWith(node, annotation);
  }

  /**
   * Field-level counterpart of {@link #isAnnotatedWith(MethodNode, Class)}.
   *
   * @param node       the field to inspect
   * @param annotation the annotation type
   * @return {@code true} if the field is annotated with it
   */
  static boolean isAnnotatedWith(FieldNode node, Class<? extends Annotation> annotation) {
    return AnnotationsKt.isAnnotatedWith(node, annotation);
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
   */

  static String getDescriptor(Class<?> clazz) {
    return DescriptorsKt.getDescriptor(clazz);
  }

  /**
   * JVM internal name for {@code clazz} (e.g. {@code java/lang/String}).
   *
   * @param clazz the class
   * @return its JVM internal name
   */
  static String getInternalName(Class<?> clazz) {
    return DescriptorsKt.getInternalName(clazz);
  }

  /**
   * JVM method descriptor matching {@code method}'s actual parameter and return types
   * (e.g. {@code (Ljava/lang/String;I)V}).
   *
   * @param method the reflected method
   * @return its JVM method descriptor
   */
  static String getDescriptor(Method method) {
    return DescriptorsKt.getDescriptor(method);
  }

  /**
   * JVM method descriptor matching {@code constructor}'s actual parameter types (return type
   * {@code V}).
   *
   * @param constructor the reflected constructor
   * @return its JVM method descriptor
   */
  static String getDescriptor(Constructor<?> constructor) {
    return DescriptorsKt.getDescriptor(constructor);
  }

  /**
   * Converts a dotted class name ({@code java.lang.Runnable}) to JVM internal form
   * ({@code java/lang/Runnable}). An already-internal name passes through unchanged. Do not pass a
   * descriptor ({@code Ljava/lang/Runnable;}) here.
   *
   * @param name a dotted or internal class name
   * @return the JVM internal name
   */
  static String toInternalName(String name) {
    return DescriptorsKt.toInternalName(name);
  }

  /**
   * JVM object type descriptor ({@code Lcom/example/Foo;}) for a class named in dotted or internal
   * form. For a reflected {@link Class}, prefer {@link #getDescriptor(Class)}.
   *
   * @param name a dotted or internal class name
   * @return its object descriptor
   */
  static String objectDescriptorOf(String name) {
    return DescriptorsKt.objectDescriptorOf(name);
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
   */
  static boolean isSubtypeOf(Map<String, ClassNode> nodes, String name, String superName) {
    return SubtypingKt.isSubtypeOf(nodes, name, superName);
  }

  /**
   * Reflection form of {@link #isSubtypeOf(Map, String, String)}: the supertype is a real class
   * instead of a name. Only usable when {@code superType} is on the current classpath.
   *
   * @param nodes     the class map to walk, keyed by JVM internal name
   * @param name      the candidate subtype's name
   * @param superType the supertype
   * @return {@code true} if {@code name} is or descends from {@code superType}
   */
  static boolean isSubtypeOf(Map<String, ClassNode> nodes, String name, Class<?> superType) {
    return SubtypingKt.isSubtypeOf(nodes, name, superType);
  }

  /**
   * Creates a fresh {@link InstructionBuilder} for assembling one method body's instruction list.
   * Equivalent to {@link InstructionBuilder#create()}.
   *
   * @see InstructionBuilder
   * @return a new, empty instruction builder
   */
  static InstructionBuilder newInstruction() {
    return InstructionBuilder.create();
  }
}
