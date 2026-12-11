@file:Suppress("DEPRECATION") // exercises the deprecated platform-kit shims that forward to obfaryn-bytecode

package com.peco2282.obfaryn.platformkit.asm

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.ALOAD
import org.objectweb.asm.Opcodes.ARETURN
import org.objectweb.asm.Opcodes.DRETURN
import org.objectweb.asm.Opcodes.FRETURN
import org.objectweb.asm.Opcodes.ACC_PUBLIC
import org.objectweb.asm.Opcodes.ACC_STATIC
import org.objectweb.asm.Opcodes.ARRAYLENGTH
import org.objectweb.asm.Opcodes.GOTO
import org.objectweb.asm.Opcodes.IADD
import org.objectweb.asm.Opcodes.IALOAD
import org.objectweb.asm.Opcodes.ICONST_0
import org.objectweb.asm.Opcodes.ICONST_2
import org.objectweb.asm.Opcodes.IDIV
import org.objectweb.asm.Opcodes.IF_ICMPLT
import org.objectweb.asm.Opcodes.IFNE
import org.objectweb.asm.Opcodes.ILOAD
import org.objectweb.asm.Opcodes.IREM
import org.objectweb.asm.Opcodes.IRETURN
import org.objectweb.asm.Opcodes.ISTORE
import org.objectweb.asm.Opcodes.POP
import org.objectweb.asm.Opcodes.V1_8
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode

class InstructionBuilderTest {

	private class BytesLoader : ClassLoader() {
		fun define(name: String, bytes: ByteArray): Class<*> = defineClass(name, bytes, 0, bytes.size)
	}

	/** Assembles a single public static method from a built body and returns the loaded method. */
	private fun staticMethod(
		className: String,
		methodName: String,
		descriptor: String,
		body: BuiltMethod,
	): java.lang.reflect.Method {
		val cn = ClassNode()
		cn.version = V1_8
		cn.access = ACC_PUBLIC
		cn.name = className
		cn.superName = "java/lang/Object"

		val mn = MethodNode(ACC_PUBLIC or ACC_STATIC, methodName, descriptor, null, null)
		body.applyTo(mn)
		cn.methods.add(mn)

		val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES)
		cn.accept(cw)
		val loaded = BytesLoader().define(className.replace('/', '.'), cw.toByteArray())
		return loaded.declaredMethods.first { it.name == methodName }
	}

	// int sumEven(int[] arr): locals 0=arr, 1=sum, 2=i
	// sum=0; i=0; while(i<len){ if(arr[i]%2==0) sum+=arr[i]; i++ } return sum
	private fun sumEvenBody(): BuiltMethod = buildMethod {
		insn(ICONST_0); varInsn(ISTORE, 1)
		insn(ICONST_0); varInsn(ISTORE, 2)
		val top = newLabel(); val next = newLabel(); val cond = newLabel()
		jump(GOTO, cond)
		mark(top)
		varInsn(ALOAD, 0); varInsn(ILOAD, 2); insn(IALOAD)
		insn(ICONST_2); insn(IREM)
		jump(IFNE, next) // odd -> skip the add
		varInsn(ILOAD, 1)
		varInsn(ALOAD, 0); varInsn(ILOAD, 2); insn(IALOAD)
		insn(IADD); varInsn(ISTORE, 1)
		mark(next); iinc(2, 1)
		mark(cond)
		varInsn(ILOAD, 2); varInsn(ALOAD, 0); insn(ARRAYLENGTH)
		jump(IF_ICMPLT, top) // loop while i < len
		varInsn(ILOAD, 1); insn(IRETURN)
	}

	@Test
	fun `core layer assembles a working sumEven loop`() {
		val m = staticMethod("gen/SumEvenCore", "sumEven", "([I)I", sumEvenBody())
		assertEquals(2 + 4 + 6, m.invoke(null, intArrayOf(1, 2, 3, 4, 5, 6)))
		assertEquals(0, m.invoke(null, intArrayOf(1, 3, 5)))
		assertEquals(0, staticMethod("gen/SumEvenEmpty", "sumEven", "([I)I", sumEvenBody()).invoke(null, intArrayOf()))
	}

	@Test
	fun `lookupSwitch routes keys and default`() {
		// each case leaves a String on the stack and breaks to the shared end; return once after.
		val body = buildMethod {
			varInsn(ILOAD, 0) // switch key
			lookupSwitch {
				it.on(1) { ldc("one") }
				it.on(2) { ldc("two") }
				it.otherwise { ldc("other") }
			}
			insn(ARETURN)
		}
		val m = staticMethod("gen/LookupSw", "pick", "(I)Ljava/lang/String;", body)
		assertEquals("one", m.invoke(null, 1))
		assertEquals("two", m.invoke(null, 2))
		assertEquals("other", m.invoke(null, 99))
	}

	@Test
	fun `tableSwitch handles contiguous keys and gaps`() {
		val body = buildMethod {
			varInsn(ILOAD, 0) // switch key
			tableSwitch(0, 3) {
				it.on(0) { ldc("zero") }
				it.on(2) { ldc("two") }
				it.otherwise { ldc("other") }
			}
			insn(ARETURN)
		}
		val m = staticMethod("gen/TableSw", "pick", "(I)Ljava/lang/String;", body)
		assertEquals("zero", m.invoke(null, 0))
		assertEquals("other", m.invoke(null, 1)) // gap -> default
		assertEquals("two", m.invoke(null, 2))
		assertEquals("other", m.invoke(null, 7)) // outside range -> default
	}

	// int run(): try { return 2/0; } catch (ArithmeticException e) { return -1; }
	private fun divCatchBody(): BuiltMethod = buildMethod {
		tryCatch(
			exceptionType = "java/lang/ArithmeticException",
			body = { insn(ICONST_2); insn(ICONST_0); insn(IDIV) },
			handler = { insn(POP); pushInt(-1) },
		)
		insn(IRETURN)
	}

	@Test
	fun `tryCatch records a handler table that catches at runtime`() {
		val m = staticMethod("gen/TryCatch", "run", "()I", divCatchBody())
		assertEquals(-1, m.invoke(null))
	}

	@Test
	fun `buildCopy remaps handler labels so cloned try-catch still catches`() {
		val b = InstructionBuilder.create()
		b.tryCatch(
			{ it.insn(ICONST_2); it.insn(ICONST_0); it.insn(IDIV) },
			"java/lang/ArithmeticException",
			{ it.insn(POP); it.pushInt(-1) },
		).insn(IRETURN)
		// Two independent clones, each with its own remapped handler table.
		val m1 = staticMethod("gen/CopyTryA", "run", "()I", b.buildCopy())
		val m2 = staticMethod("gen/CopyTryB", "run", "()I", b.buildCopy())
		assertEquals(-1, m1.invoke(null))
		assertEquals(-1, m2.invoke(null))
	}

	@Test
	fun `ifThen helper runs body only when condition holds`() {
		// if arg == 0 return 0 (IFNE skips the body when arg != 0), else return arg.
		val body = buildMethod {
			varInsn(ILOAD, 0)
			ifThen(IFNE) {
				insn(ICONST_0); insn(IRETURN)
			}
			varInsn(ILOAD, 0); insn(IRETURN)
		}
		val m = staticMethod("gen/IfThen", "f", "(I)I", body)
		assertEquals(0, m.invoke(null, 0))
		assertEquals(42, m.invoke(null, 42))
	}

	@Test
	fun `build is single-use and rejects later mutation`() {
		val b = InstructionBuilder.create()
		b.pushInt(7).insn(IRETURN)
		val m = staticMethod("gen/BuildOnce", "f", "()I", b.build())
		assertEquals(7, m.invoke(null))
		assertThrows(IllegalStateException::class.java) { b.build() }
		assertThrows(IllegalStateException::class.java) { b.insn(IRETURN) }
	}

	@Test
	fun `buildCopy is reusable and produces independent instruction lists`() {
		val b = InstructionBuilder.create()
		val l = b.newLabel()
		b.jump(GOTO, l).mark(l).pushInt(3).insn(IRETURN)
		val a = b.buildCopy()
		val c = b.buildCopy()
		// No node instance is shared between the two cloned lists.
		val aNodes = generateSequence(a.instructions().first) { it.next }.toList()
		val cNodes = generateSequence(c.instructions().first) { it.next }.toList()
		assertEquals(aNodes.size, cNodes.size)
		aNodes.forEach { an -> assert(cNodes.none { it === an }) }
		assertArrayEquals(
			intArrayOf(3, 3),
			intArrayOf(
				staticMethod("gen/CopyA", "f", "()I", a).invoke(null) as Int,
				staticMethod("gen/CopyC", "f", "()I", c).invoke(null) as Int,
			),
		)
	}

	@Test
	fun `pushFloat and pushDouble preserve negative zero`() {
		// -0.0 must not collapse to FCONST_0/DCONST_0 (which push +0.0); it changes 1/x, copySign, etc.
		val negF = staticMethod("gen/NegZeroF", "v", "()F", buildMethod { pushFloat(-0.0f); insn(FRETURN) })
		assertEquals(Int.MIN_VALUE, java.lang.Float.floatToRawIntBits(negF.invoke(null) as Float))
		val posF = staticMethod("gen/PosZeroF", "v", "()F", buildMethod { pushFloat(0.0f); insn(FRETURN) })
		assertEquals(0, java.lang.Float.floatToRawIntBits(posF.invoke(null) as Float))
		val negD = staticMethod("gen/NegZeroD", "v", "()D", buildMethod { pushDouble(-0.0); insn(DRETURN) })
		assertEquals(Long.MIN_VALUE, java.lang.Double.doubleToRawLongBits(negD.invoke(null) as Double))
		val posD = staticMethod("gen/PosZeroD", "v", "()D", buildMethod { pushDouble(0.0); insn(DRETURN) })
		assertEquals(0L, java.lang.Double.doubleToRawLongBits(posD.invoke(null) as Double))
	}
}
