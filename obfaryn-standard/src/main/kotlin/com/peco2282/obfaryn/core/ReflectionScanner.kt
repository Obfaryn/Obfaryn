package com.peco2282.obfaryn.core

import com.peco2282.obfaryn.api.ObfuscationContext
import com.peco2282.obfaryn.api.PlatformContext
import com.peco2282.obfaryn.core.keep.KeepRules
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.Frame
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.lang.invoke.LambdaMetafactory

/** Protects names used by straightforward constant-string reflection calls. */
internal object ReflectionScanner {
  /** `MethodHandles.Lookup` finders whose first two arguments are `(Class refc, String name, ...)`. */
  private val LOOKUP_METHOD_FINDERS = setOf("findStatic", "findVirtual", "findSpecial")
  /** `findConstructor(Class refc, MethodType type)` carries no name literal; the member is always `<init>`. */
  private const val LOOKUP_CONSTRUCTOR_FINDER = "findConstructor"
  private val LOOKUP_FIELD_FINDERS = setOf(
    "findGetter", "findSetter", "findStaticGetter", "findStaticSetter", "findVarHandle", "findStaticVarHandle")
  /** A dotted/internal class name with no dynamic parts. */
  private val CONSTANT_CLASS_NAME = Regex("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*")

  /** `Class.forName`'s spelling of an array of a reference type, e.g. `[Lcom.app.Item;`. */
  private val ARRAY_CLASS_NAME = Regex("\\[+L([^;]+);")
  private val FIELD_UPDATERS = setOf("Integer", "Long", "Reference")
    .mapTo(hashSetOf()) { "java/util/concurrent/atomic/Atomic${it}FieldUpdater" }

  /**
   * Scans for reflection whose names must be protected.
   *
   * @param applicationRoots Internal package prefixes of the application's own classes, used only by
   *   the experimental dynamic scan to decide whether a non-constant reflective name looks like it
   *   targets application code.
   * @param experimentalDynamicScan Opt-in: also emit an advisory (no automatic keep) when a
   *   `Class.forName`/`ClassLoader.loadClass` argument is built dynamically (not a clean literal) yet
   *   carries a constant fragment matching an application package. This is a heuristic with possible
   *   false positives, so it is off by default and never keeps anything on its own.
   */
  fun scan(
    context: ObfuscationContext,
    keep: KeepRules,
    applicationRoots: List<String> = emptyList(),
    experimentalDynamicScan: Boolean = false,
  ): List<String> {
    val warnings = linkedSetOf<String>()
    // In a cross-artifact assembly the target may live in a sibling; its members need the same protection.
    val siblings = (context as? PlatformContext)?.wholeProgramView?.classes.orEmpty()
    fun classNode(name: String): ClassNode? = context.classes[name] ?: siblings[name]
    for (node in context.classes.values) for (method in node.methods) {
      val frames by lazy {
        runCatching { Analyzer(object : SourceInterpreter(ASM9) {
          override fun copyOperation(insn: AbstractInsnNode, value: SourceValue): SourceValue = value
        }).analyze(node.name, method) }.getOrNull()
      }
      for ((index, insn) in method.instructions.withIndex()) {
        if (insn is InvokeDynamicInsnNode) protectSerializableLambda(insn, keep)
        if (insn !is MethodInsnNode) continue
        // getDeclaredMethod(name, parameterTypes) puts an array construction between
        // the name literal and the call. Scan a bounded straight-line window.
        val location = "${node.name}.${method.name}${method.desc}"
        when {
          (insn.owner == "java/lang/Class" && insn.name == "forName" && insn.desc.startsWith("(Ljava/lang/String;")) ||
            (insn.owner == "java/lang/ClassLoader" && insn.name == "loadClass" && insn.desc.startsWith("(Ljava/lang/String;")) ||
            (insn.owner == "java/lang/invoke/MethodHandles\$Lookup" && insn.name == "findClass") -> {
            // Resolve the class-name argument by dataflow: the first parameter sits at
            // stackSize - argCount. Keep it only when a single string literal actually reaches the
            // argument. A nearest-constant window could pick an unrelated literal (keeping the wrong
            // class and renaming the real one), and it also missed loadClass and the 3-arg forName.
            val frame = frames?.get(index)
            val argCount = Type.getArgumentTypes(insn.desc).size
            val nameSource = frame?.takeIf { it.stackSize >= argCount }?.getStack(frame.stackSize - argCount)
            val value = ((nameSource?.insns?.singleOrNull() as? LdcInsnNode)?.cst as? String)
              ?.let { ARRAY_CLASS_NAME.matchEntire(it)?.groupValues?.get(1) ?: it }
            if (value != null && value.matches(CONSTANT_CLASS_NAME)) {
              keep.keepClass(value)
              warnings += "Possible reflective class reference: $value at $location (class kept)"
            } else if (experimentalDynamicScan) {
              dynamicApplicationPrefix(insn, frames, method, context, applicationRoots)?.let { prefix ->
                warnings += "Possible dynamic reflective class reference near $location: a non-constant " +
                  "class name is built from the application prefix '$prefix'. Renamed classes under it will " +
                  "not match at runtime; add an explicit keep for the affected classes or exclude them from " +
                  "renaming. (experimental diagnostic; nothing kept automatically)"
              }
            }
          }
          insn.owner == "java/lang/Class" && insn.name in setOf("getMethod", "getDeclaredMethod", "getField", "getDeclaredField") -> {
            val frame = frames?.get(index)
            val argumentCount = Type.getArgumentTypes(insn.desc).size
            val receiver = frame?.takeIf { it.stackSize > argumentCount }
              ?.getStack(frame.stackSize - argumentCount - 1)
            val owners = receiver?.insns.orEmpty().mapNotNull { source ->
              val literal = ((source as? LdcInsnNode)?.cst as? Type)
                ?.takeIf { it.sort == Type.OBJECT }?.internalName
              literal ?: if (source is MethodInsnNode &&
                ((source.owner == "java/lang/Class" && source.name == "forName") ||
                  (source.owner == "java/lang/ClassLoader" && source.name == "loadClass")) &&
                source.desc.startsWith("(Ljava/lang/String;")) {
                val origin = frames?.get(method.instructions.indexOf(source))
                val count = Type.getArgumentTypes(source.desc).size
                val nameSource = origin?.getStack(origin.stackSize - count)?.insns?.singleOrNull() as? LdcInsnNode
                (nameSource?.cst as? String)?.replace('.', '/')
              } else null
            }.toSet()
            val literalName = frame?.takeIf { it.stackSize >= argumentCount }
              ?.getStack(frame.stackSize - argumentCount)?.insns?.singleOrNull() as? LdcInsnNode
            val memberName = literalName?.cst as? String
            if (owners.isEmpty() || receiver?.insns?.size != owners.size || memberName == null) {
              warnings += "Unresolved reflective member target at $location; use an explicit owner/member keep rule"
              continue
            }
            val visited = mutableSetOf<String>()
            fun protect(owner: String) {
              if (!visited.add(owner)) return
              val target = classNode(owner) ?: return
              if (insn.name in setOf("getMethod", "getDeclaredMethod")) {
                target.methods.filter { it.name == memberName }.forEach { keep.keepMethod(owner, it.name, it.desc) }
              } else {
                target.fields.filter { it.name == memberName }.forEach { keep.keepField(owner, it.name) }
              }
              if (insn.name in setOf("getMethod", "getField")) {
                target.superName?.let(::protect)
                target.interfaces.forEach(::protect)
              }
            }
            owners.forEach(::protect)
            warnings += "Reflective member target: ${owners.sorted()}:$memberName at $location (owner-scoped keep)"
          }
          insn.owner == "java/lang/invoke/MethodHandles\$Lookup" &&
            (insn.name in LOOKUP_METHOD_FINDERS || insn.name in LOOKUP_FIELD_FINDERS || insn.name == LOOKUP_CONSTRUCTOR_FINDER) -> {
            val frame = frames?.get(index)
            val argumentCount = Type.getArgumentTypes(insn.desc).size
            // Instance call on Lookup: args start at stackSize-argumentCount; refc is always arg0.
            val refc = frame?.takeIf { it.stackSize >= argumentCount }
              ?.getStack(frame.stackSize - argumentCount)?.insns?.singleOrNull() as? LdcInsnNode
            val owner = (refc?.cst as? Type)?.takeIf { it.sort == Type.OBJECT }?.internalName
            val memberName = if (insn.name == LOOKUP_CONSTRUCTOR_FINDER) "<init>" else {
              val nameLiteral = frame?.takeIf { it.stackSize >= argumentCount - 1 }
                ?.getStack(frame.stackSize - argumentCount + 1)?.insns?.singleOrNull() as? LdcInsnNode
              nameLiteral?.cst as? String
            }
            if (owner == null || memberName == null) {
              warnings += "Unresolved MethodHandles.Lookup target at $location; use an explicit owner/member keep rule"
              continue
            }
            val visited = mutableSetOf<String>()
            fun protect(candidate: String) {
              if (!visited.add(candidate)) return
              val target = classNode(candidate) ?: return
              if (insn.name in LOOKUP_FIELD_FINDERS) {
                target.fields.filter { it.name == memberName }.forEach { keep.keepField(candidate, it.name) }
              } else {
                target.methods.filter { it.name == memberName }.forEach { keep.keepMethod(candidate, it.name, it.desc) }
              }
              // Keep inherited targets too: findStatic, findVarHandle and the static field/getter
              // finders resolve a member declared in a supertype, so an inherited target must be kept
              // up the hierarchy as well, not only for the virtual finders. Walking a supertype that
              // does not declare the member is harmless (the name filter above matches nothing there).
              // Only the constructor finder is excluded, since <init> is never inherited.
              if (insn.name != LOOKUP_CONSTRUCTOR_FINDER) {
                target.superName?.let(::protect)
                target.interfaces.forEach(::protect)
              }
            }
            protect(owner)
            warnings += "MethodHandles.Lookup target: $owner:$memberName at $location (owner-scoped keep)"
          }
          insn.owner in FIELD_UPDATERS && insn.name == "newUpdater" -> {
            // newUpdater(Class owner, [Class fieldType,] String field): the field must be declared by owner itself.
            val frame = frames?.get(index)
            val argumentCount = Type.getArgumentTypes(insn.desc).size
            fun literal(argument: Int) = (frame?.takeIf { it.stackSize >= argumentCount }
              ?.getStack(frame.stackSize - argumentCount + argument)?.insns?.singleOrNull() as? LdcInsnNode)?.cst
            val owner = (literal(0) as? Type)?.takeIf { it.sort == Type.OBJECT }?.internalName
            val fieldName = literal(argumentCount - 1) as? String
            if (owner == null || fieldName == null) {
              warnings += "Unresolved atomic field updater target at $location; use an explicit owner/member keep rule"
              continue
            }
            keep.keepField(owner, fieldName)
            warnings += "Atomic field updater target: $owner:$fieldName at $location (owner-scoped keep)"
          }
          insn.owner == "java/util/ResourceBundle" && insn.name == "getBundle" -> {
            // A base name can denote bundle classes: Name, Name_ja, Name_ja_JP...
            val frame = frames?.get(index)
            val argumentCount = Type.getArgumentTypes(insn.desc).size
            val baseName = ((frame?.takeIf { it.stackSize >= argumentCount }
              ?.getStack(frame.stackSize - argumentCount)?.insns?.singleOrNull() as? LdcInsnNode)?.cst as? String)
              ?.replace('.', '/') ?: continue
            val bundles = (context.classes.keys + siblings.keys).filter { it == baseName || it.startsWith("${baseName}_") }
            if (bundles.isEmpty()) continue
            bundles.forEach(keep::keepClassNameOnly)
            warnings += "Resource bundle classes: ${bundles.sorted()} at $location (class names kept)"
          }
        }
      }
    }
    return warnings.toList()
  }

  /**
   * Keeps what a serializable lambda is found again by. The compiler's `$deserializeLambda$` compares
   * the implementation method, the functional interface and every type in their signatures with string
   * literals (switching on their hash codes), so none of those names can be remapped.
   */
  private fun protectSerializableLambda(site: InvokeDynamicInsnNode, keep: KeepRules) {
    if (site.bsm.owner != "java/lang/invoke/LambdaMetafactory" || site.bsm.name != "altMetafactory") return
    val flags = site.bsmArgs.getOrNull(3) as? Int ?: return
    if (flags and LambdaMetafactory.FLAG_SERIALIZABLE == 0) return
    val interfaceMethod = site.bsmArgs[0] as? Type ?: return
    val implementation = site.bsmArgs[1] as? Handle ?: return
    val functionalInterface = Type.getReturnType(site.desc)
    keep.keepMethod(functionalInterface.internalName, site.name, interfaceMethod.descriptor)
    keep.keepMethod(implementation.owner, implementation.name, implementation.desc)
    val signatures = listOf(interfaceMethod.descriptor) +
      implementation.desc.takeIf { it.startsWith("(") }.let(::listOfNotNull)
    val types = signatures.flatMap { Type.getArgumentTypes(it).toList() + Type.getReturnType(it) } +
      functionalInterface + Type.getObjectType(implementation.owner)
    types.map { if (it.sort == Type.ARRAY) it.elementType else it }.filter { it.sort == Type.OBJECT }
      .forEach { keep.keepClassNameOnly(it.internalName) }
  }

  /**
   * A constant string fragment that genuinely **flows into** the [call]'s class-name argument and
   * names (or prefixes) an application package — the signal that a dynamically built reflective name
   * targets the obfuscated application. Returns null when none matches or there are no app roots.
   *
   * Unlike a straight-line window scan, this follows the method's dataflow ([flowingConstants]) so it
   * sees fragments assembled by a `StringBuilder` chain (Java 8 `"com.app." + x`), by a
   * `makeConcatWithConstants` recipe (Java 9+ string concat, whose constants live in the bootstrap
   * arguments rather than as `LDC`s), and read from a `static final String` constant — and it ignores
   * a nearby literal that does not actually reach the argument, so it both catches more and warns less.
   */
  private fun dynamicApplicationPrefix(
    call: MethodInsnNode, frames: Array<Frame<SourceValue>?>?, method: MethodNode,
    context: ObfuscationContext, applicationRoots: List<String>,
  ): String? {
    if (applicationRoots.isEmpty()) return null
    return flowingConstants(call, frames, method, context).firstOrNull { literal ->
      val normalized = literal.replace('.', '/')
      applicationRoots.any { root ->
        normalized == root || normalized.startsWith("$root/") || (normalized.isNotEmpty() && "$root/".startsWith(normalized))
      }
    }
  }

  /**
   * The constant string fragments that flow into [call]'s first (class-name) argument, resolved
   * through the source-dataflow frames: `LDC` strings, the constant arguments of a `StringBuilder`
   * `append`/`<init>` chain, the literal text and constant bootstrap arguments of a
   * `makeConcatWithConstants` site, and the value of a referenced `static final String`. Bounded by a
   * visited set, so a cyclic or deep graph terminates. Best-effort: anything it cannot resolve to a
   * constant is simply omitted (that part is the genuinely dynamic portion of the name).
   */
  private fun flowingConstants(
    call: MethodInsnNode, frames: Array<Frame<SourceValue>?>?, method: MethodNode, context: ObfuscationContext,
  ): List<String> {
    frames ?: return emptyList()
    fun frameOf(insn: AbstractInsnNode) = frames.getOrNull(method.instructions.indexOf(insn))
    /** The single constant String feeding the last argument of a StringBuilder/concat call, if any. */
    fun constantArgument(insn: MethodInsnNode): String? {
      val frame = frameOf(insn) ?: return null
      if (frame.stackSize < 1) return null
      return ((frame.getStack(frame.stackSize - 1).insns.singleOrNull() as? LdcInsnNode)?.cst as? String)
    }
    val fragments = mutableListOf<String>()
    val seen = mutableSetOf<AbstractInsnNode>()
    fun resolve(producers: Collection<AbstractInsnNode>) {
      for (source in producers) {
        if (!seen.add(source)) continue
        when {
          source is LdcInsnNode && source.cst is String -> fragments += source.cst as String
          source is FieldInsnNode && source.opcode == Opcodes.GETSTATIC ->
            (context.classes[source.owner]?.fields?.firstOrNull { it.name == source.name }?.value as? String)
              ?.let { fragments += it }
          source is InvokeDynamicInsnNode && source.name == "makeConcatWithConstants" -> {
            // Java 9+ string concat: the literal text and constant operands live in the bootstrap
            // arguments (recipe + \u0002 constants), not as LDCs; the \u0001 holes are the dynamic args.
            (source.bsmArgs.firstOrNull() as? String)?.split('\u0001', '\u0002')
              ?.filter { it.isNotEmpty() }?.forEach { fragments += it }
            source.bsmArgs.drop(1).filterIsInstance<String>().forEach { fragments += it }
            val frame = frameOf(source) ?: continue
            val count = Type.getArgumentTypes(source.desc).size
            for (i in 0 until count) resolve(frame.getStack(frame.stackSize - count + i).insns)
          }
          source is MethodInsnNode && source.owner == "java/lang/StringBuilder" && source.name == "toString" -> {
            // Java 8 string concat: new StringBuilder([const]).append(const).append(x)...toString().
            // Scan the linear chain back to the NEW, collecting the constant String arg of each
            // StringBuilder <init>/append (the builder value itself does not flow from these calls).
            var cursor: AbstractInsnNode? = source.previous
            var steps = 0
            while (cursor != null && steps < 256) {
              if (cursor is org.objectweb.asm.tree.TypeInsnNode &&
                cursor.opcode == Opcodes.NEW && cursor.desc == "java/lang/StringBuilder") break
              if (cursor is MethodInsnNode && cursor.owner == "java/lang/StringBuilder" &&
                (cursor.name == "append" || cursor.name == "<init>")) constantArgument(cursor)?.let { fragments += it }
              cursor = cursor.previous
              steps++
            }
          }
        }
      }
    }
    val callFrame = frameOf(call) ?: return emptyList()
    val callArgs = Type.getArgumentTypes(call.desc).size
    if (callFrame.stackSize < callArgs) return emptyList()
    resolve(callFrame.getStack(callFrame.stackSize - callArgs).insns)
    return fragments
  }
}
