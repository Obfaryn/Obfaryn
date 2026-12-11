package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.transformer.StringEncryptionCodec
import com.peco2282.obfaryn.api.transformer.StringEncryptionResult
import com.peco2282.obfaryn.bytecode.asm.buildMethod
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*
import java.util.Base64

/** Per-literal keyed masking with ciphertext feedback; obfuscation, not cryptographic secrecy. */
class RollingStringEncryptionCodec : StringEncryptionCodec {
  override fun encrypt(value: String, key: Int): StringEncryptionResult {
    val bytes = ByteArray(value.length * 2)
    var state = key xor 0x6A09E667
    value.forEachIndexed { index, character ->
      state = Integer.rotateLeft(state + index + 0x3C6EF372, 13) * -1640531527
      val cipher = (character.code xor state xor (state ushr 16)) and 0xffff
      bytes[index * 2] = (cipher ushr 8).toByte()
      bytes[index * 2 + 1] = cipher.toByte()
      state = Integer.rotateLeft(state xor cipher, 7) + key + index
    }
    return StringEncryptionResult(Base64.getEncoder().encodeToString(bytes), key)
  }

  override fun generateDecryptor(owner: String, method: MethodNode) {
    // Built with the obfaryn-bytecode InstructionBuilder; the decode loop's branches carry no
    // hand-written stack-map frames because StringEncryptionTransformer recomputes frames on output.
    val built = buildMethod {
      val loop = newLabel()
      val done = newLabel()
      fun rotate(bits: Int) { ldc(bits); invokeStatic("java/lang/Integer", "rotateLeft", "(II)I") }

      invokeStatic("java/util/Base64", "getDecoder", "()Ljava/util/Base64\$Decoder;")
      varInsn(Opcodes.ALOAD, 0)
      invokeVirtual("java/util/Base64\$Decoder", "decode", "(Ljava/lang/String;)[B")
      varInsn(Opcodes.ASTORE, 2)

      varInsn(Opcodes.ALOAD, 2); insn(Opcodes.ARRAYLENGTH); insn(Opcodes.ICONST_1); insn(Opcodes.IUSHR)
      intInsn(Opcodes.NEWARRAY, Opcodes.T_CHAR); varInsn(Opcodes.ASTORE, 3)
      insn(Opcodes.ICONST_0); varInsn(Opcodes.ISTORE, 4)
      varInsn(Opcodes.ILOAD, 1); ldc(0x6A09E667); insn(Opcodes.IXOR); varInsn(Opcodes.ISTORE, 5)

      mark(loop)
      varInsn(Opcodes.ILOAD, 4); varInsn(Opcodes.ALOAD, 3); insn(Opcodes.ARRAYLENGTH)
      jump(Opcodes.IF_ICMPGE, done)

      varInsn(Opcodes.ILOAD, 5); varInsn(Opcodes.ILOAD, 4); insn(Opcodes.IADD)
      ldc(0x3C6EF372); insn(Opcodes.IADD); rotate(13)
      ldc(-1640531527); insn(Opcodes.IMUL); varInsn(Opcodes.ISTORE, 5)

      varInsn(Opcodes.ALOAD, 2); varInsn(Opcodes.ILOAD, 4); insn(Opcodes.ICONST_1); insn(Opcodes.ISHL)
      insn(Opcodes.BALOAD); ldc(255); insn(Opcodes.IAND); ldc(8); insn(Opcodes.ISHL)
      varInsn(Opcodes.ALOAD, 2); varInsn(Opcodes.ILOAD, 4); insn(Opcodes.ICONST_1); insn(Opcodes.ISHL)
      insn(Opcodes.ICONST_1); insn(Opcodes.IADD); insn(Opcodes.BALOAD); ldc(255); insn(Opcodes.IAND)
      insn(Opcodes.IOR); varInsn(Opcodes.ISTORE, 6)

      varInsn(Opcodes.ALOAD, 3); varInsn(Opcodes.ILOAD, 4); varInsn(Opcodes.ILOAD, 6)
      varInsn(Opcodes.ILOAD, 5); insn(Opcodes.IXOR)
      varInsn(Opcodes.ILOAD, 5); ldc(16); insn(Opcodes.IUSHR); insn(Opcodes.IXOR)
      insn(Opcodes.I2C); insn(Opcodes.CASTORE)

      varInsn(Opcodes.ILOAD, 5); varInsn(Opcodes.ILOAD, 6); insn(Opcodes.IXOR); rotate(7)
      varInsn(Opcodes.ILOAD, 1); insn(Opcodes.IADD); varInsn(Opcodes.ILOAD, 4); insn(Opcodes.IADD)
      varInsn(Opcodes.ISTORE, 5)
      iinc(4, 1); jump(Opcodes.GOTO, loop)

      mark(done)
      typeInsn(Opcodes.NEW, "java/lang/String"); insn(Opcodes.DUP); varInsn(Opcodes.ALOAD, 3)
      invokeSpecial("java/lang/String", "<init>", "([C)V")
      insn(Opcodes.ARETURN)
    }
    method.maxLocals = 7
    method.maxStack = 6
    built.applyTo(method)
  }
}
