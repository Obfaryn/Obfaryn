package com.peco2282.obfaryn.bytecode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

/** Java-usage coverage for the hierarchy resolver: it must be drivable without Kotlin syntax. */
class ClassHierarchyJavaTest {
  private static ClassNode node(String name, String superName, String... interfaces) {
    ClassNode n = new ClassNode();
    n.name = name;
    n.superName = superName;
    n.access = Opcodes.ACC_PUBLIC;
    for (String i : interfaces) {
      n.interfaces.add(i);
    }
    return n;
  }

  @Test
  void resolvesAssignabilityFromJava() {
    Map<String, ClassNode> classes = new LinkedHashMap<>();
    classes.put("A", node("A", "java/lang/Object"));
    classes.put("B", node("B", "A"));
    // Java sees the full three-argument constructor (no Kotlin default): pass the class loader.
    try (ClassHierarchy hierarchy =
        new ClassHierarchy(classes, Collections.emptyList(), ClassLoader.getSystemClassLoader())) {
      assertTrue(hierarchy.isAssignable("A", "B"));
      assertTrue(hierarchy.isAssignable("java/lang/Object", "B"));
      assertFalse(hierarchy.isAssignable("B", "A"));
      assertNull(hierarchy.lookup("not/present/Type"));
    }
  }
}
