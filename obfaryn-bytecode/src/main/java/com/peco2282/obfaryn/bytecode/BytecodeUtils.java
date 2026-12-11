package com.peco2282.obfaryn.bytecode;

import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.annotation.Annotation;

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

}
