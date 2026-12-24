package com.peco2282.obfaryn.bytecode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.peco2282.obfaryn.bytecode.asm.BuiltMethod;
import com.peco2282.obfaryn.bytecode.asm.InstructionBuilder;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Proves obfaryn-bytecode is usable from plain Java: the fluent {@link InstructionBuilder}, the
 * {@link BytecodeUtils} factory, and the Kotlin top-level helpers ({@code AnnotationsKt},
 * {@code DescriptorsKt}) all call cleanly from Java, and a Java-assembled method runs on the JVM.
 */
class BytecodeJavaUsageTest {

  private static final class Loader extends ClassLoader {
    Class<?> define(String name, byte[] bytes) {
      return defineClass(name, bytes, 0, bytes.length);
    }
  }

  @Test
  void buildsAndRunsAMethodAssembledFromJava() throws Exception {
    // Java fluent chain: build `static String get() { return "hi"; }`.
    BuiltMethod body = InstructionBuilder.create()
        .ldc("hi")
        .insn(Opcodes.ARETURN)
        .build();

    ClassNode node = new ClassNode();
    node.version = Opcodes.V1_8;
    node.access = Opcodes.ACC_PUBLIC;
    node.name = "com/peco2282/obfaryn/bytecode/GeneratedFromJava";
    node.superName = "java/lang/Object";

    MethodNode method = new MethodNode(
        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "get", "()Ljava/lang/String;", null, null);
    body.applyTo(method);
    node.methods.add(method);

    ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
    node.accept(writer);
    Class<?> generated =
        new Loader().define("com.peco2282.obfaryn.bytecode.GeneratedFromJava", writer.toByteArray());

    Object result = generated.getMethod("get").invoke(null);
    assertEquals("hi", result);
  }

  @Test
  void applyingABuiltMethodTwiceThrows() {
    BuiltMethod body = InstructionBuilder.create().ldc("hi").insn(Opcodes.ARETURN).build();
    MethodNode first = new MethodNode(
        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "a", "()Ljava/lang/String;", null, null);
    MethodNode second = new MethodNode(
        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "b", "()Ljava/lang/String;", null, null);
    body.applyTo(first);
    // The instructions were moved into `first`; a second apply would only re-add handlers.
    org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> body.applyTo(second));
  }

  @Test
  void buildCopyAfterBuildThrows() {
    // build() consumes the builder (BuiltMethod.applyTo moves the shared list out); buildCopy() is
    // the reuse path and must run before build(), else it would iterate an emptied list.
    InstructionBuilder builder = InstructionBuilder.create().ldc("hi").insn(Opcodes.ARETURN);
    builder.build();
    org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, builder::buildCopy);
  }

  @Test
  void asmUtilsFactoryIsUsableFromJava() {
    assertNotNull(BytecodeUtils.newInstruction());
  }

  @Test
  void kotlinAnnotationHelperIsCallableFromJava() {
    MethodNode annotated = new MethodNode();
    annotated.visibleAnnotations =
        Collections.singletonList(new AnnotationNode("Lorg/bukkit/event/EventHandler;"));
    assertTrue(AnnotationsKt.isAnnotatedWith(annotated, "org.bukkit.event.EventHandler"));
    assertFalse(AnnotationsKt.isAnnotatedWith(new MethodNode(), "org.bukkit.event.EventHandler"));
  }

  @Test
  void kotlinDescriptorHelpersAreCallableFromJava() {
    assertEquals("java/lang/String", DescriptorsKt.toInternalName("java.lang.String"));
    assertEquals("Ljava/lang/String;", DescriptorsKt.objectDescriptorOf("java.lang.String"));
  }
}
