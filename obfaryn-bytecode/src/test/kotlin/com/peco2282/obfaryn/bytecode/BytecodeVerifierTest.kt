package com.peco2282.obfaryn.bytecode

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.MethodNode

class BytecodeVerifierTest {
  @Test
  fun `a valid method verifies`() {
    val m = MethodNode(Opcodes.ACC_STATIC, "ok", "()V", null, null)
    m.instructions.add(InsnNode(Opcodes.RETURN))
    assertTrue(BytecodeVerifier.isVerifiable(m))
    assertNull(BytecodeVerifier.verify("com/example/C", m))
    assertTrue(BytecodeVerifier.verifies("com/example/C", m))
  }

  @Test
  fun `a stack-imbalanced method fails verification`() {
    // IADD with an empty stack is invalid.
    val m = MethodNode(Opcodes.ACC_STATIC, "bad", "()V", null, null)
    m.instructions.add(InsnNode(Opcodes.IADD))
    m.instructions.add(InsnNode(Opcodes.RETURN))
    assertTrue(BytecodeVerifier.isVerifiable(m))
    assertNotNull(BytecodeVerifier.verify("com/example/C", m))
    assertFalse(BytecodeVerifier.verifies("com/example/C", m))
  }

  @Test
  fun `abstract and native methods are not verifiable`() {
    assertFalse(BytecodeVerifier.isVerifiable(MethodNode(Opcodes.ACC_ABSTRACT, "a", "()V", null, null)))
    assertFalse(BytecodeVerifier.isVerifiable(MethodNode(Opcodes.ACC_NATIVE, "n", "()V", null, null)))
  }

  @Test
  fun `verify overwrites an understated maxStack in place`() {
    val m = MethodNode(Opcodes.ACC_STATIC, "ok", "()V", null, null)
    m.instructions.add(InsnNode(Opcodes.ICONST_0))
    m.instructions.add(InsnNode(Opcodes.POP))
    m.instructions.add(InsnNode(Opcodes.RETURN))
    m.maxStack = 0 // deliberately understated
    assertNull(BytecodeVerifier.verify("com/example/C", m))
    assertTrue(m.maxStack >= 1, "maxStack should be recomputed in place")
  }
}
