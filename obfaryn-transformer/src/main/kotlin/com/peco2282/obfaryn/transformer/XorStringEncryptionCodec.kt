package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.transformer.StringEncryptionCodec
import com.peco2282.obfaryn.api.transformer.StringEncryptionResult
import com.peco2282.obfaryn.bytecode.asm.buildMethod
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*
import java.util.Base64

class XorStringEncryptionCodec : StringEncryptionCodec {
  override fun encrypt(value: String, key: Int): StringEncryptionResult {
    // Encode per UTF-16 code unit (2 bytes/char, big-endian), like RollingStringEncryptionCodec,
    // so a lone surrogate round-trips. A UTF-8 round-trip turns an unpaired surrogate into U+FFFD
    // and corrupts the decoded literal (StringEncryptionTransformer documents the round-trip as
    // required, and this codec is wired into production via config.diversifyStringCodecs).
    val bytes = ByteArray(value.length * 2)
    value.forEachIndexed { index, character ->
      val cipher = (character.code xor (key + index * 31)) and 0xffff
      bytes[index * 2] = (cipher ushr 8).toByte()
      bytes[index * 2 + 1] = cipher.toByte()
    }
    return StringEncryptionResult(Base64.getEncoder().encodeToString(bytes), key)
  }

  override fun generateDecryptor(owner: String, method: MethodNode) {
    val built = buildMethod {
      val l0 = newLabel()   // Loop start
      val l1 = newLabel()   // Loop end

      // data = Base64.getDecoder().decode(s)
      invokeStatic("java/util/Base64", "getDecoder", "()Ljava/util/Base64\$Decoder;")
      varInsn(Opcodes.ALOAD, 0)
      invokeVirtual("java/util/Base64\$Decoder", "decode", "(Ljava/lang/String;)[B")
      varInsn(Opcodes.ASTORE, 2)

      // chars = new char[data.length >>> 1]
      varInsn(Opcodes.ALOAD, 2); insn(Opcodes.ARRAYLENGTH); insn(Opcodes.ICONST_1); insn(Opcodes.IUSHR)
      intInsn(Opcodes.NEWARRAY, Opcodes.T_CHAR); varInsn(Opcodes.ASTORE, 3)

      // i = 0
      insn(Opcodes.ICONST_0)
      varInsn(Opcodes.ISTORE, 4)

      mark(l0)
      // if (i >= chars.length) break
      varInsn(Opcodes.ILOAD, 4)
      varInsn(Opcodes.ALOAD, 3)
      insn(Opcodes.ARRAYLENGTH)
      jump(Opcodes.IF_ICMPGE, l1)

      // chars[i] = (char)((((data[i*2] & 0xff) << 8) | (data[i*2+1] & 0xff)) ^ (key + i * 31))
      varInsn(Opcodes.ALOAD, 3)
      varInsn(Opcodes.ILOAD, 4)
      varInsn(Opcodes.ALOAD, 2)
      varInsn(Opcodes.ILOAD, 4); insn(Opcodes.ICONST_1); insn(Opcodes.ISHL)
      insn(Opcodes.BALOAD); pushInt(255); insn(Opcodes.IAND); pushInt(8); insn(Opcodes.ISHL)
      varInsn(Opcodes.ALOAD, 2)
      varInsn(Opcodes.ILOAD, 4); insn(Opcodes.ICONST_1); insn(Opcodes.ISHL); insn(Opcodes.ICONST_1); insn(Opcodes.IADD)
      insn(Opcodes.BALOAD); pushInt(255); insn(Opcodes.IAND)
      insn(Opcodes.IOR)
      varInsn(Opcodes.ILOAD, 1)
      varInsn(Opcodes.ILOAD, 4); pushInt(31); insn(Opcodes.IMUL); insn(Opcodes.IADD)
      insn(Opcodes.IXOR)
      insn(Opcodes.I2C)
      insn(Opcodes.CASTORE)

      iinc(4, 1)
      jump(Opcodes.GOTO, l0)

      mark(l1)
      // return new String(chars)
      typeInsn(Opcodes.NEW, java.lang.String::class)
      insn(Opcodes.DUP)
      varInsn(Opcodes.ALOAD, 3)
      invokeSpecial(java.lang.String::class, "<init>", "([C)V")
      insn(Opcodes.ARETURN)
    }

    method.maxLocals = 5
    method.maxStack = 6
    built.applyTo(method)
  }
}
