package com.peco2282.obfaryn.transformer

import com.peco2282.obfaryn.api.transformer.StringEncryptionCodec
import com.peco2282.obfaryn.api.transformer.StringEncryptionResult
import com.peco2282.obfaryn.platformkit.asm.buildMethod
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.*
import java.nio.charset.StandardCharsets
import java.util.Base64

class XorStringEncryptionCodec : StringEncryptionCodec {
  override fun encrypt(value: String, key: Int): StringEncryptionResult {
    val bytes = value.toByteArray(StandardCharsets.UTF_8)
    for (i in bytes.indices) bytes[i] = (bytes[i].toInt() xor (key + i * 31)).toByte()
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

      // i = 0
      insn(Opcodes.ICONST_0)
      varInsn(Opcodes.ISTORE, 3)

      mark(l0)
      // if (i >= data.length) break
      varInsn(Opcodes.ILOAD, 3)
      varInsn(Opcodes.ALOAD, 2)
      insn(Opcodes.ARRAYLENGTH)
      jump(Opcodes.IF_ICMPGE, l1)

      // data[i] = (byte)(data[i] ^ (key + i * 31))
      varInsn(Opcodes.ALOAD, 2)
      varInsn(Opcodes.ILOAD, 3)
      insn(Opcodes.DUP2)
      insn(Opcodes.BALOAD)
      varInsn(Opcodes.ILOAD, 1)
      varInsn(Opcodes.ILOAD, 3)
      pushInt(31)          // Expand BIPUSH 31
      insn(Opcodes.IMUL)
      insn(Opcodes.IADD)
      insn(Opcodes.IXOR)
      insn(Opcodes.BASTORE)

      iinc(3, 1)
      jump(Opcodes.GOTO, l0)

      mark(l1)
      // return new String(data, UTF_8)
      typeInsn(Opcodes.NEW, "java/lang/String")
      insn(Opcodes.DUP)
      varInsn(Opcodes.ALOAD, 2)
      fieldInsn(Opcodes.GETSTATIC, "java/nio/charset/StandardCharsets", "UTF_8", "Ljava/nio/charset/Charset;")
      invokeSpecial("java/lang/String", "<init>", "([BLjava/nio/charset/Charset;)V")
      insn(Opcodes.ARETURN)
    }

    method.maxLocals = 4
    method.maxStack = 6
    built.applyTo(method)
  }
}
