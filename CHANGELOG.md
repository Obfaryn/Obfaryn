# Changelog

This file records user-visible changes in reverse chronological order. Start with
**Unreleased** when upgrading from the latest release; use a versioned section when
upgrading across older releases. Entries describe behavior, while setup and usage
belong in the [README](README.md) and the guides under [`docs/`](docs/).

Format loosely follows [Keep a Changelog](https://keepachangelog.com/). Each version below is
correlated with `gradle.properties`' `releaseVersion` at the time of its "Bump to" commit; a
lightweight Git tag (`v1.0.0`, `v1.1.0-RC1`, `v1.1.0`) marks that commit. **Unreleased** collects
changes made after the latest such tag.

## [Unreleased]

### Added

- Cross-artifact `assemble` now accepts a class that more than one artifact ships, provided the copies
  are byte-identical — the shaded/bundled-duplicate case, where several artifacts each bundle the same
  compiled class. The duplicate enters the shared rename universe once (so it gets one consistent new
  name everywhere it is referenced) and the renamed class is written back into every artifact that
  shipped it. A class defined under the same internal name with *different* content (for example a body
  pass transformed one copy, or two generated helpers collide) is still rejected as a genuine conflict.
  Previously any duplicate internal name failed the assembly outright.

### Fixed

- Gradle plugin: the `obfuscateJar` and `smokeTestObfuscatedJar` tasks read the project's runtime and
  compile classpaths but did not declare them as task inputs, so a sibling project's JAR that is on
  the classpath but not needed to compile the project itself (e.g. a `runtimeOnly` project dependency)
  was not guaranteed to be built first. `obfuscateJar` could then read a missing or stale dependency
  JAR — degrading hierarchy and frame resolution — and `smokeTestObfuscatedJar` could fork a JVM with
  the sibling JAR missing and fail with `NoClassDefFoundError`. The dependency configurations are now
  declared as inputs (and the smoke-test classpath wired as the resolvable configuration), so their
  producing tasks run first. (Configuration-cache compatibility of these tasks is a separate, still
  open item.)
- `abi-diff --consumer` missed a broken reference made through an inherited member: when a consumer
  called a method (or read a field) it inherited from a supertype, the bytecode names the subclass as
  the owner, so the literal owner match never found the removed member declared in the supertype and
  the consumer was reported binary-compatible although it would fail with `NoSuchMethodError`/
  `NoSuchFieldError`. The reference now resolves up the old JAR's class and interface hierarchy to the
  declaring class. The exit-code gate (which already compares the declared surface) is unchanged.
- Renaming virtual methods could produce an archive that threw `AbstractMethodError` when a lambda or
  method reference targeted a functional interface whose single abstract method collided by name with
  a narrowing override in a subinterface (e.g. a generic `accept(T)` erased to `accept(Object)` plus a
  declared `accept(String)`). The method declarations were renamed while the lambda's `invokedynamic`
  name — which carries no descriptor to disambiguate — kept the original, so linkage failed. Such
  colliding functional-interface families now keep their original names.
- The virtualization pass's call-graph resolution searched interface default methods before the
  superclass chain, the reverse of JVM method resolution; a method a superclass actually provides
  could be dropped from the reachable-method closure when an interface default shared its name. The
  superclass chain is now searched first.
- A virtualized `bastore` into a `boolean[]` stored `value != 0` instead of the JVM's `value & 1`, so
  an even non-zero value stored into a `boolean[]` read back as `true` rather than `false`. (Not
  reachable from `javac`/`kotlinc` output, which only stores 0/1 there; a fidelity fix for other
  inputs.)

## [1.17.1]

### Fixed

- `integrityKeyBinding=KEY` together with renaming (the default) produced an archive whose encrypted
  strings decoded to garbage, without a warning. The generated class that holds the key constant was
  tracked under its name before renaming, so the constant was never written to the renamed class. It is
  now tracked through renaming, and a build that loses the key constant fails instead of publishing.

## [1.17.0]

### Fixed

- An input whose classes are stored below another root, such as an executable Spring Boot JAR
  (`BOOT-INF/classes/`) or a WAR (`WEB-INF/classes/`), is now rejected with an explanation. Its classes
  used to be moved to the archive root without a warning, which produced an archive that could not start.
  An archive with libraries in `BOOT-INF/lib/` or `WEB-INF/lib/` is rejected too, because the classes in
  them would stay untransformed. Obfuscate the plain application JAR first, then package the result.

### Changed

- Cross-artifact `assemble`: every artifact may now externalize its string and number constants
  (`externalizeStrings`/`externalizeNumbers`) into the resource-backed constant store. Previously the
  assembly accepted the option on at most one artifact, because each wrote the same fixed store
  resource behind a reader class of the same name and, on a shared class loader, the first archive's
  store shadowed the rest. Each externalizing artifact now gets an independent store (a per-artifact
  resource path and a distinctly named reader), so their stores coexist on one loader. The first
  externalizing artifact keeps the canonical store, so a single-artifact build and an assembly with
  one externalizing artifact are byte-identical to before.

## [1.16.1]

### Fixed

- Release process: the publish workflow's SPI-compatibility gate could not fetch a baseline that
  is published only to the self-hosted Maven mirrors, because they sit behind a WAF (Cloudflare)
  that rejects the default `Python-urllib` User-Agent with HTTP 403. `scripts/verify-api-compatibility.py`
  now sends a plain, descriptive User-Agent so the baseline read reaches the origin. No library or
  CLI bytecode changes: 1.16.1 republishes the 1.16.0 content (the Part B number-obfuscation
  constant-folding advisory and the `foldResistant` strategy metadata), whose Maven artifacts were
  never uploaded because this gate failed to fetch its baseline.

## [1.16.0]

### Added

- A build-time diagnostic now warns when number obfuscation leaves high-value numeric constants
  recoverable by **constant folding**. The default number scheme replaces a literal with a reversible
  expression whose operands are all compile-time constants (e.g. `Long.reverseBytes(Long.rotateRight(
  encoded, n))`), which a value-propagating decompiler folds straight back — so salts, keys and
  thresholds can be read from the output; the salt even leaks from a `@Virtualize` class, because its
  constructor and class initializer are ineligible for virtualization and fall back to this scheme.
  The one advisory names the affected classes (and the `@Virtualize`-constructor subset) and points to
  the remedies that already exist: `--externalize-numbers` (stores the value in a resource read at run
  time) or a fold-resistant number strategy. It changes no bytecode and is suppressed when the active
  strategy declares itself fold-resistant (new `NumberObfuscationStrategy.foldResistant`, default
  `false`) or the values are externalized.
- A build-time diagnostic now warns when `@HotPath` exempts application code that still carries
  high-value string literals or non-trivial numeric constants: because `@HotPath` suppresses all body
  obfuscation, those secrets ship in plaintext. The warning reports the class and the counts so the
  author can move the secret off the hot path or narrow `@HotPath`. It changes no bytecode and fires
  only for a literal kind whose global pass is enabled. The warning is now computed against what
  actually ships: a transformer that implements the new `HotPathConstantHardener` SPI declares which
  classes it hardened (for example by hoisting the constants), and the diagnostic omits those, so a
  pass that removes the plaintext also silences the (now-false) warning.
- Cross-artifact assembly (`assemble`, `obfarynAssembly`) now supports per-artifact call indirection,
  prelinking and integrity sealing (including `integrityKeyBinding`), which were rejected before. They
  run after the whole-program rename; each sealed JAR verifies itself.
- `obfarynAssembly` now applies a subproject's `transformationPackage(...)` recipes and `pipeline { }`
  configurers instead of failing. A custom renaming pass is not run, and a warning says so.
- `StandardPassIds.METADATA_STRIP` and `StandardPassIds.NULL_CHECK_MESSAGES`, both part of
  `StandardPassIds.all`.
- Serializable classes that keep their name now declare their original default `serialVersionUID`
  (`StandardPassIds.SERIAL_VERSION`), so the original and the obfuscated program can read each other's
  streams. Enums, records, interfaces and classes excluded from obfuscation are unchanged.
- Output verification now also checks reference types as the JVM verifier does when frames are recomputed.
  A wrongly typed body fails the build instead of throwing `VerifyError` at run time.

### Changed

- In a cross-artifact assembly, passes ordered after the rename and `OutputProcessor.beforeWrite` hooks
  now run after the whole-program rename and see final names, as in a single-artifact run. They used to
  run before it, contrary to their declared order. Growth budgets still accumulate from the original body.
- Artifacts of one assembly that share a body seed no longer draw the same generated helper names. Their
  output for a given seed therefore differs from earlier versions; it is still reproducible.
- An artifact with `dryRun` is now rejected by an assembly; it used to be ignored and the JAR written.

- `stripDebugInfo` (on by default) also removes Kotlin's `DebugMetadata`, which recorded the original file,
  class, method and local names of every suspend function. Coroutine stack traces recovered through that
  annotation lose those elements.
- `stripParameterNames` also blanks "null cannot be cast to non-null type ..." messages, and
  `stripDataClassToString` also covers JVM 8 targets, data classes whose first property is internal or of a
  value-class type, value classes and `data object`s.
- The manifest is now the first entry of the output JAR, so `JarInputStream` can read it.
- `TransformationEngine` publishes its output only after it is completely written. A failure leaves an
  existing file untouched instead of truncated.

### Fixed

- Renaming gave a private or static method, or a field, a name that a subclass or caller already used for an
  inherited member, so the wrong member was read or called.
- Renaming broke Java serialization hooks (`writeObject`, `readObject`, `readResolve` and others) of classes
  that are serializable only through a supertype, and deserialization of serializable lambdas.
- Names passed as constants to `Lookup.findClass`, the atomic field updaters, `ResourceBundle.getBundle` (class
  bundles) or `Class.forName` with an array name were renamed away. In an assembly this also applied to
  reflective member lookups into a sibling artifact.
- Renaming crashed on Java 21 pattern switches with enum-constant labels.
- Dispatch control flow produced a class rejected with `VerifyError` when a local slot was reused for
  unrelated reference types.
- `floatingPointConstantFields` returned `0.0` when a superclass initializer called into the class; such
  classes now keep the inline expression.
- Call indirection failed at run time for calls with more than 253 argument slots; they stay direct.
- Constant-field extraction and interface-method virtualization skipped class files compiled with
  `--enable-preview`.
- Cross-artifact assembly failed with "a referenced type ... is not on the classpath" when control-flow
  obfuscation or virtualization was enabled for an artifact whose code merges types defined in a sibling
  artifact. Sibling types are now resolved, both for stack-map frames and for virtualized calls.
- Cross-artifact assembly silently ignored an artifact's `chainedKeys`, `splitKeyMaterial`,
  `recomputeFrames` and annotation keep/strip settings, and did not verify the output of a `strong`
  artifact. These now apply as in a single-artifact run, as does the "No methods virtualized" warning.
- Cross-artifact assembly now also uses the class path configured for a single artifact when renaming and
  recomputing frames; a dependency named only there used to be reported as missing.
- Repeating a CLI option (for example to override one from `--profile`, `--preset` or `@file`) silently
  reset the other options of the same help section, such as `--protection strong` and
  `--application-package` when `--seed` was given twice. All other options are now kept.
- An `assemble --artifact-args` file now accepts option values in any case (`--protection strong`) and
  repeated options with the last one winning, like the `obfuscate` command line; both were rejected.
- `obfaryn diagnose` and verification-failure messages no longer list the standard metadata and
  null-check stripping passes as extension passes.
- The API-compatibility gate (`scripts/verify-api-compatibility.py`, run by CI Verification and
  Publish) now fetches each baseline jar from the self-hosted release repositories first, falling
  back to Maven Central, instead of reading Central directly. Central rate-limits shared CI runner
  IPs and routinely returned HTTP 429 on the baseline read, failing the gate on an infrastructure
  hiccup rather than a real SPI break; the self-hosted mirrors carry every release tag and are not
  rate-limited. An unreachable mirror fails over quickly to the next source. `--repo` still takes
  precedence for an explicit override.

### Documented

- The renamer's native-method keep is now a documented, tested contract: a class that declares a
  `native` method keeps its class name, field names, `native` method names and static/non-overridable
  method names, so a hand-written JNI library keeps working with the default
  `Java_<package>_<Class>_<method>` link symbols and `GetFieldID`-by-name lookups. Overridable
  instance methods are still renamed with their inheritance family (override correctness); keep them
  explicitly if native code resolves them via `GetMethodID`. This is existing behavior, now pinned by
  `NativeMethodRenameKeepTest` so it cannot silently regress. No behavior change.

## [1.15.1]

Bug-fix release: correctness fixes across renaming, string encryption, the CLI diagnostics, the
Gradle plugin, publishing and the bytecode-authoring SPI, plus performance fixes. No new features
and no public API additions or removals, so this is a patch over 1.15.0.

### Changed

- `obfarynAssembly` now carries each assembled subproject's `packageIds` and `useDefaultPackage`
  into the whole-program run, and fails with a clear per-subproject message when a subproject
  configures `transformationPackage { }` (custom packages) or `pipeline { }` configurers — which the
  shared assembly session cannot yet apply — instead of silently producing an assembly output
  without them.
- The Gradle `annotationPolicy { }` builder now rejects a policy that could never match (a blank or
  non-JVM field/method descriptor, or an empty target set) instead of accepting it silently.
- A cross-artifact assembly now rejects more than one artifact externalizing constants
  (`constantStore`), matching the existing call-indirection/integrity guards: the artifacts would
  otherwise share one constant-store resource and decode against foreign data on a shared class loader.
- `obfaryn abi-diff` now reports incompatible access changes as breaking — a `public` → `protected`
  (or lower) member, a `static` ↔ instance flip, a `class` ↔ `interface` flip, and a newly `final`
  or `abstract` member — which previously keyed identically in both JARs and were reported as
  "no public API changes".
- `StandardPassIds.all` now includes `DECODER_VIRTUALIZATION`, so a consumer that uses the set to
  tell the standard recipe apart from extensions classifies it correctly.

### Fixed

- Inherited `static` methods invoked through a subclass owner (`Sub.foo()` where `foo` is declared on
  `Base`) are no longer renamed inconsistently, which produced a `NoSuchMethodError` at run time.
- A lambda whose functional interface also declares an overloaded `default` method of the same SAM
  name no longer keeps its old name while the abstract method is renamed (`AbstractMethodError`).
- A Bukkit `ConfigurationSerializable` with only a `(Map)` constructor (no `deserialize`/`valueOf`)
  now keeps its class name, so YAML deserialization is no longer broken by renaming.
- Classes that implement `Serializable`/`Externalizable` transitively (through a superclass or a
  library/JDK supertype) now keep their field names, so default serialization is preserved. Enums are
  excluded, matching the JVM's by-name enum serialization.
- The optional `XorStringEncryptionCodec` (selected via `diversifyStringCodecs`) no longer corrupts
  string literals containing unpaired surrogates; it now encodes per UTF-16 code unit.
- String encryption no longer silently skips preview-version class files (class minor version
  `0xFFFF`).
- Kotlin `Intrinsics` null-check parameter/property names no longer leak inside virtualized methods
  (the name-stripping pass now runs before virtualization compiles the body).
- Reflection keep-rules now also recurse for targets reached via `MethodHandles.Lookup.findStatic`,
  `findVarHandle` and the static getter/setter finders; hyphenated Kotlin method names (e.g.
  `box-impl`) de-obfuscate correctly in stack traces; and dotted `Class.forName("com.app.X")`
  literals in multi-release classes are now scanned.
- `consistency-check` no longer raises a false MISMATCH for an artifact's own copy of a class that
  another artifact also ships, no longer conflates two JARs with the same file name, and no longer
  walks the supertype chain for constructors.
- `assemble` now validates that a `--artifact-args` file exists before use (a missing path was
  otherwise treated as a literal argument and the build ran with default settings).
- `diagnose` no longer garbles a method descriptor when the method name also appears earlier in the
  identity, and the hand-rolled JSON writers (`diagnose`, `--report`, `abi-diff`) now escape control
  characters per RFC 8259, so their output is always valid JSON.
- `abi-diff` (and the `verify-api-compatibility.py` release gate built on it) no longer treats a
  method-local or anonymous class as a removed/added public type when its compiler-assigned ordinal
  shifts — e.g. a public Kotlin `object : Iface {}` renamed `…$build$1` → `…$build$4` after unrelated
  code is added to the enclosing method. Such classes carry an `EnclosingMethod` attribute and are an
  implementation detail no consumer can bind to by name, so the shift is no longer a false "breaking"
  result.
- Published and integrity-sealed artifacts no longer inherit owner-only (`0600`) permissions from
  their staging file; the umask-default/pre-existing permissions are restored (POSIX, best-effort).
- A blank `SIGNING_KEY` / `signingKey` is now treated as unset instead of applying signing with an
  empty key, and the build-time Dokka jackson version pin applies only to Dokka's resolver rather
  than every project configuration.
- Bytecode-authoring SPI: `BuiltMethod.insertBefore` prepends the spliced body's exception handlers
  so an enclosing handler no longer shadows them; `InstructionBuilder.buildCopy()` throws
  `IllegalStateException` if the builder was already consumed by `build()`; `PlatformUtils`'
  `methodCallClosure` resolves a call target up the super/interface chain and follows `invokedynamic`
  (lambda/method-reference) bodies; `tableSwitch` no longer overflows for wide ranges;
  `BytecodeVerifier.verify` restores `maxStack`/`maxLocals` when analysis fails; `ControlFlowGraph`
  no longer reports a trailing debug-only label block as unreachable; `ClassHierarchy` no longer
  leaks a class-file `InputStream`; and `NameMapping` parsing no longer throws on a field name that
  contains `)` without `(`.

### Performance

- Annotation-bundle resolution now caches negative results, so a non-bundle annotation no longer
  re-opens every classpath JAR on each use.
- `ResourceReferenceScanner` scans each text resource once with a single combined pattern (was
  O(classes × resources)); `VirtualizationAnalyzer` validates branch targets in O(1); and
  `ControlFlowGraph.blockContaining` answers from a one-time identity index instead of a per-call
  linear scan.

## [1.15.0]

### Added

- Gradle: an `obfarynProfiles` help task that lists the profiles selectable with
  `obfaryn { profile = "..." }` — the shared built-ins plus any added with `registerProfile` — as the
  Gradle counterpart of the CLI's `list-profiles`.
- Gradle: the `output { }` block now also accepts `verify` and `reproducible`, aliases of the flat
  `verifyOutput` / `reproducible` properties, so output behavior can be configured in the same block.
  The README documents the recommended DSL style (nested feature blocks plus top-level headline
  scalars) and the distinction between profiles, CLI presets and `registerProfile`.
- `scripts/verify-ktor-runtime.py` — a networked runtime-compatibility check that builds a pinned
  real **Ktor/Netty HTTP server** (coroutine handlers, routing with path and body parameters, and
  `kotlinx.serialization` content negotiation), records the original server's responses, then starts
  each transformed plain application JAR against the same external dependencies and requires
  byte-identical HTTP responses. It covers the OSS strong recipe and, when a Pro provider JAR is
  present, the Pro provider in both `encrypt-classes` modes. Library dependencies resolve into an
  isolated Gradle user home (default `build/compat-gradle-home`) so the check never writes into
  `~/.gradle`.
- `scripts/verify-springboot-web-runtime.py` — a networked runtime-compatibility check for a pinned
  Spring Boot **web** (MVC REST) application over HTTP: embedded Tomcat, `@RestController` request
  mapping, path and body parameters, and Jackson HTTP message conversion. It records the original
  server's responses and requires each transformed plain application JAR to reproduce them byte for
  byte. Complements the existing `WebApplicationType.NONE` check. Documents two standard keeps the
  web stack needs — keeping the DTOs (reflective Jackson property binding) and
  `--keep-method-parameters` (Spring MVC `@PathVariable`/`@RequestParam` name inference) — and that
  `pro:encrypt-classes=true` is incompatible with Spring classpath component scanning.
- `scripts/verify-jackson-polymorphic.py` — a networked runtime-compatibility check that builds a
  Jackson polymorphic round-trip program (`@JsonTypeInfo(use = Id.NAME)` + `@JsonSubTypes`,
  `@JsonProperty` wire keys, a Java record) and requires each transformed plain application JAR to
  reproduce the original output. Confirms the `Id.NAME` type-id pattern survives renaming of the
  subtype classes (the type id lives in kept strings, not the class name).
- `scripts/verify-jpa-hibernate-runtime.py` — a networked runtime-compatibility check that boots
  Hibernate ORM against an in-memory H2 database (schema generation from an `@Entity`, persist,
  find-by-id, a JPQL entity+property query) and requires each transformed plain application JAR to
  reproduce the original output. Confirms an ORM persistence layer survives the OSS strong recipe and
  the Pro provider (both `encrypt-classes` modes) with the entities kept.
- `scripts/verify-kotlin-coroutines.py` — a networked runtime-compatibility check that builds a
  standalone Kotlin coroutines/Flow program (suspend state machines, Flow operators, async/await
  structured concurrency, channels) and requires each transformed plain application JAR to reproduce
  the original aggregate, confirming the compiler's synthetic continuation machinery survives the
  OSS strong recipe and the Pro provider (both `encrypt-classes` modes).
- `scripts/verify-bytecode-shapes.py` — a dependency-free (javac only) control-flow correctness
  stressor over many awkward bytecode shapes (default-only/dense/string switches, synchronized,
  try-finally, try-with-resources, labeled break/continue, do-while, ternary), checked under the
  light and aggressive `dispatch` control-flow paths and the Pro provider.
- `scripts/verify-grpc-runtime.py` — a networked runtime-compatibility check that compiles a
  service `.proto` with `protoc` + the gRPC Java plugin and makes real unary and server-streaming
  calls over gRPC's in-process transport, requiring each transformed plain application JAR to
  reproduce the original result. Keeps the generated stub package; the hand-written service
  implementation (an override of the generated base) is obfuscated.
- `scripts/verify-protobuf-runtime.py` — a networked runtime-compatibility check that compiles a
  `.proto` with `protoc` and round-trips a protobuf-java message (nested/repeated/map fields), requiring
  each transformed plain application JAR to reproduce the original output. Keeps the generated
  protobuf package (its descriptor/reflection machinery is renamer-fragile).
- The virtualization pass now reports **selector match counts** as `--transformation-report` metrics:
  `selectorMatched` (how many methods `--virtualize-method` matched, before eligibility) and
  `selectorEligible` (how many of those were virtualizable), present only when the match count is
  non-zero. A build can confirm a selector reached its intended methods ("matched N, M eligible")
  from the machine-readable report without an extra build-log line; the zero-match case is still a
  warning. `ObfuscationResult.transformerReports` exposes the same metrics in-memory.
- `obfaryn abi-diff --consumer JAR` (repeatable) extends the two-JAR surface diff to **transitive
  impact**: each consumer JAR's own references are scanned, and the ones that land on a member the new
  JAR removed or whose descriptor it changed (matched by the old key the consumer was compiled
  against), or on a class the new JAR dropped, are reported as breaking call sites with their
  enclosing consumer method — so "the surface changed" becomes "this downstream artifact's call to X
  breaks". A consumer that references none of the changed surface is reported binary-compatible.
  `--consumer` refines the report (text and `--json`) only; the exit code still gates on the producer
  surface. Reads the consumer JARs only.

### Fixed

- CLI tab-completion now offers the right value candidates for `--virtualization-mode`,
  `--integrity-key-binding` and `--chained-keys`. These options shared the `MODE` parameter label, so
  the generated completion script collided their candidate lists into one variable and completed them
  with the wrong set (or nothing). They now use distinct labels (`SELECTION`, `BINDING`, `CHAIN`).
- Control-flow obfuscation no longer produces bytecode the JVM rejects (`VerifyError: Bad
  instruction`) for a **default-only switch** — a `switch (x) { default: … }`, which javac compiles to
  a zero-case `lookupswitch` (and which generated gRPC `MethodHandlers.invoke` dispatch contains).
  Carrying that degenerate switch through the block-layout change produced a form the runtime verifier
  rejected, while the ASM-level `--verify-output` check did not catch it. The pass now normalizes a
  no-case switch to the equivalent `POP; GOTO default` before rearranging or flattening. Non-degenerate
  switches (one or more cases) were unaffected.

### Changed

- The `obfuscate` CLI `--help` now groups its options under English section headings — Recipe & scope,
  Renaming & packages, Strings & numbers, Control flow & arithmetic, Virtualization, Stripping &
  metadata, Integrity & keys, Keep & exclude, Output & diagnostics, Budgets (advanced) — and the usage
  synopsis is abbreviated to `[OPTIONS]`. Option names, defaults and behavior are unchanged; this is a
  help-layout change only, and it applies to both `obfaryn obfuscate` and the legacy top-level
  `obfaryn` invocation.
- `scripts/verify-springboot-runtime.py` now resolves its Spring Boot fixture dependencies into the
  isolated Gradle user home (`build/compat-gradle-home`, override with `$OBFARYN_COMPAT_GRADLE_HOME`),
  matching the other framework runtime checks, so it no longer writes into `~/.gradle`.
- **Platform provider modules (`obfaryn-platform-paper`, `obfaryn-platform-springboot`,
  `obfaryn-platform-mc-mod`) are no longer published to Maven Central.** They continue to publish to
  the self-hosted Maven repositories (`maven.peco2282.com`, `maven.obfaryn.com`) on every release.
  Consumers that resolved a platform provider from Central must add one of the self-hosted
  repositories. The core libraries (`obfaryn-api`, `-annotations`, `-bytecode`, `-core`,
  `-transformer`, `-standard`, `-runtime`, `-gradle-plugin`) are unchanged and remain on Central.
  Versioning stays lockstep — every module still shares one release version.
- **Retired the `obfaryn-platform-kit` module and its Maven coordinate.** Its live platform-authoring
  helpers moved to `obfaryn-api` under the new `com.peco2282.obfaryn.api.platform` package
  (`methodCallClosure`, the context-aware `isSubtypeOf` overloads, the reflected `keep*` /
  `excludeMethodFromVirtualization` actions, the `memberKey` conversions and the Java `PlatformUtils`
  facade) — update imports from `com.peco2282.obfaryn.platformkit.*` to
  `com.peco2282.obfaryn.api.platform.*`. The `@Deprecated` shims that merely forwarded to
  `obfaryn-bytecode` (`ASMUtils`, `isAnnotatedWith`, `descriptor`/`internalName`/`toInternalName`/
  `objectDescriptorOf`, the `Map`-based `isSubtypeOf`, the `InstructionBuilder` aliases) are removed;
  use the `obfaryn-bytecode` equivalents directly. The platform provider JARs (`obfaryn-platform-paper`
  etc.) are unaffected — they bundled these helpers and now compile against `obfaryn-api`.

## [1.14.1]

### Added

- `@ObfuscationBundle(strip = true)` — a bundle (composite annotation) can now ask Obfaryn to remove
  itself from the shipped artifact. A composite is an ordinary user annotation, so by default its own
  usage rides through to the output even though the Obfaryn annotations it carries are stripped;
  marking the composite `@ObfuscationBundle(strip = true)` removes, after expansion and policy
  resolution have read them, both the composite usage and the annotations that bundle contributed to
  each node, so the output keeps no map of which members the author marked. Annotations written
  directly on a node are untouched. Removal is by descriptor and output-wide, so a non-Obfaryn type a
  stripping bundle carries is removed wherever it appears; keep such a type elsewhere with
  `--keep-annotation` (an explicit keep overrides a bundle strip). The default `strip = false` keeps
  the previous behavior. Adding the element does not change any existing bundle.

### Fixed

- Restored the public constructor compatibility of `obfaryn-transformer`'s `StringEncryptionTransformer`.
  The 1.14.0 string-codec-diversity work added a `codecPool` parameter to the primary constructor,
  which changed the JVM constructor descriptor and dropped the previously published
  `(java.util.Random, StringEncryptionCodec, KeySeedSource, KeyChainMixer)` form — a binary-incompatible
  change to the documented external-provider SPI that broke consumers compiled against it with
  `NoSuchMethodError`. `codecPool` is now a settable `var` property (like the existing `constantStore`
  and `decoderTargets`) instead of a constructor parameter, so the prior constructor is available again.
  Enabling `--diversify-string-codecs` still draws one codec per class exactly as before, and output is
  unchanged when the option is off.

## [1.14.0]

### Added

- String codec diversity (off by default). `--diversify-string-codecs` on the CLI,
  `string { diversifyCodecs = true }` in Gradle, or
  `diversifyStringCodecs` on the config, draws one string codec per class from the built-in set (the
  configured `strategy` plus the other bundled codecs) instead of using one codec for the whole
  archive. Each class encrypts its literals and emits its single decryptor with the same per-class
  codec, so a static attack that recognizes one codec and reimplements its decoder once no longer
  covers every class — the analyst must handle each class's scheme or fall back to running the
  per-class decoder. This is baseline diversity: it does **not** remove the per-class decoder oracle
  (an attacker who runs the shipped decoder is unaffected); oracle removal and per-site variance are a
  separate, stronger layer. Off keeps the single-codec path, byte-identical to builds without the
  option. Round-trip holds for every class regardless of which codec it drew.

### Fixed

- `scripts/residual-leak-scan.py` no longer counts a renamed name that survives **only** as an
  annotation element value (such as the `"roles"` in `@SerializedName("roles")`, which must stay
  verbatim for the framework even though it equals a renamed field's original name) as a leaked
  reference. Such names are now reported separately as advisory "preserved annotation values" (new
  `annotationValues`/`annotationValueCount` fields and a dedicated output line), keeping the
  genuine-reference leak count accurate instead of inflating it. Names that survive inside
  `kotlin.Metadata` stay classified as genuine leaks. `--fail-on-leak` no longer trips on a
  preserved annotation value.

## [1.13.0]

### Added

- Decoder virtualization (off by default). `--virtualize-decoders` on the CLI,
  `virtualization { decoders = true }` in Gradle, or `virtualizeDecoders` on the config virtualizes the
  injected runtime decoder itself, so the plain, reversible decode routine is no longer present in the
  shipped bytecode — a tool that recovers values by lifting or emulating the shipped decoder now meets a
  virtual program instead. On its own, with the built-in open-source codec, this does **not** defeat
  static recovery: the decode algorithm is public and the per-site key material stays at the call sites,
  so a source-aware attacker can still reimplement decode (a static-recovery reproduction confirms the
  same strings are recovered with and without this flag). Its protective value is realized with a
  non-public codec — where the shipped decoder is the only implementation of the algorithm — and
  alongside hiding the key/tweak material. v1 covers the per-class string decryptor, selected by the
  identity each string pass records and virtualized in a later pass that runs before renaming, in
  eligible mode (a decoder that cannot be encoded keeps its bytecode). The decryptor's existing per-site
  cache is unchanged, so the interpreter runs only on the first access of each string site and
  steady-state cost is the same. Requires string encryption; byte-identical output when off.
- Follow-virtualization for lambdas (off by default). `--virtualize-follow-lambdas` on the CLI,
  `virtualization { followLambdas = true }` in Gradle, or `virtualizeFollowLambdas` on the config also
  virtualizes the synthetic bodies of lambdas and SAM conversions created inside a selected method, so
  logic written inline in a lambda is sealed without hand-extracting it to a named method. Targets are
  found by owner analysis over original identities — the `LambdaMetafactory` implementation handle of
  an `invokedynamic` lambda and `EnclosingMethod`-tagged synthetic classes (e.g. `object : Runnable`) —
  and followed transitively, so the selection survives renaming. A lambda is left alone when its
  enclosing method is not selected (so `@HotPath`/`@NoVirtualize` propagate), when a user exclusion
  matches it, or when its body calls the new `com.peco2282.obfaryn.annotations.Obfaryn.noVirtualize()`
  marker — the per-lambda opt-out, a no-op that is stripped from output so nothing references it.
  Requires virtualization to be enabled.
- Floating-point constant field hoisting for numeric obfuscation (off by default). `--floating-point-constant-fields`
  on the CLI, `number { floatingPointFields = true }` in Gradle, or `floatingPointConstantFields` on the
  config hoists each selected `float`/`double` literal out of its method body into a synthesized
  `private static final` field, read back with a single `GETSTATIC`; the per-value obfuscation moves
  into a one-time `<clinit>` assignment (the field carries no `ConstantValue` attribute, so it is not
  re-inlined). This keeps a hot, non-virtualizable method's steady state at one field read while still
  removing the plaintext literal from its body, instead of an inline arithmetic expression evaluated on
  every call. Applies to `float`/`double` only (inline `int`/`long` arithmetic is already cheap) and
  only where `--externalize-numbers` does not already store the value; requires numeric obfuscation.
  Off is byte-identical to the inline path.
- Required-virtualization guardrail (off by default). `--require-virtualized REGEX` (repeatable) on
  the CLI, `virtualize { requireMethods = listOf("...") }` in Gradle, or `requiredVirtualized` on the
  config fails the build unless each regex matches at least one *selected and eligible* method, tested
  against the original `owner.name(descriptor)` identity (substring match). It closes a gap the
  existing strict mode leaves open: strict only fails when a *selected* method cannot be encoded, or
  when nothing is selected at all — it does **not** notice one specific core method silently dropping
  out of selection because a selector pattern was renamed/removed or a `@Virtualize` annotation was
  deleted, while other methods stay selected. With the contract, such a regression fails the build
  instead of shipping that method in plaintext. Empty is a no-op (byte-identical output).

## [1.12.0]

### Added

- External constant storage for string and numeric constants (off by default, per kind). With
  `--externalize-strings` / `--externalize-numbers` on the CLI, `string { externalize = true }` /
  `number { externalize = true }` in Gradle, or `externalizeStrings` / `externalizeNumbers` on the
  config, the selected constants are written to one archive resource (`META-INF/obfaryn/c0`) read at
  run time by an injected dependency-free Java 8 reader, instead of inline constant-pool entries: for
  strings the encrypted payload, for numbers the value (replacing its arithmetic expression). Each use
  site reconstructs its value by byte offset — ordinary integer constants, so an enabled
  integer-arithmetic pass obfuscates those too. String externalization requires string encryption
  (key handling, per-class cache and decoder unchanged); numeric externalization requires numeric
  obfuscation. Leaving a kind off is byte-identical to the inline/arithmetic path. The externalized
  value leaves the application class's constant pool entirely, defeating plain constant scanning of
  the class; it is not a cryptographic or anti-dump guarantee (dumping the resource recovers it).
- Preset discovery and authoring on the CLI. `obfaryn list-presets --show` prints each preset's
  argument lines inline (names and paths only without it), and `obfaryn save-preset NAME
  --from-profile PROFILE` writes a built-in profile's options to an editable `<dir>/NAME.args` preset
  (project-local `.obfaryn/presets` by default, or `--preset-dir`; `--force` to overwrite), bridging
  profiles and presets — start from a bundle, then tweak the file and apply it with `--preset NAME`.
- Grouped Gradle DSL blocks for options that were only flat. `exclude { classes/resources/renaming }`,
  `annotations { keepObfaryn/keep/strip }`, `integrity { privateKey/publicKey/keyBinding/chainedKeys/
  splitKeyMaterial }` and `applyMapping { from("...") }` each group related settings; every block is
  backed by the same values as the existing flat properties (either form works, last write wins), so
  no existing build changes behavior.
- `--profile NAME` on the CLI, plus `obfaryn list-profiles`. The `minimal`, `balanced` and
  `aggressive` bundles the Gradle plugin offers as `profile = "..."` are now shared with the CLI from
  a single definition, so a one-flag invocation reaches a sensible configuration. Like `--preset`,
  `--profile` is consumed before parsing and is a baseline, not a lock — any explicit option after it
  wins. `list-profiles` prints each built-in profile and the settings it applies. The Gradle
  `registerProfile` (custom profiles) is unchanged.
- `@ObfuscationBundle` meta-annotation (composite policy annotations). A new annotation in
  `obfaryn-annotations`, applied to an `annotation class`, marks it as a *bundle*: a user-defined
  composite that stands in for the Obfaryn (or extension) policy annotations placed on the same
  declaration. Before policy resolution Obfaryn copies the bundle declaration's carried annotations
  onto every class, method or field that uses the bundle, so the existing annotation-driven selection
  — built-in passes and host-loaded extension recipes alike — resolves them unchanged. For example a
  single `@SecureHot` can expand to `@Protection(STRONG) @HotPath`. It is opt-in (only annotations
  carrying `@ObfuscationBundle` are expanded), resolves the declaration from the input or the
  configured classpath (a declaration that cannot be found is left unexpanded), carries fixed argument
  values, and recurses into nested bundles with a cycle guard. An annotation written directly on a
  declaration takes precedence over the same annotation contributed by a bundle; a self-conflicting
  bundle is rejected with a message naming it. The bundle composes annotations that already have
  meaning to some pass; it does not create new transformation behavior (write a `Transformer` for that).
- Obfaryn policy annotations are stripped from the output by default. Obfaryn's own build-time
  annotations (`com.peco2282.obfaryn.annotations.*`, including `@ObfuscationBundle` and the annotations
  a bundle carries) are `BINARY`-retained — invisible to runtime reflection, but plainly visible to
  `javap`/decompilers, where `@Protection(STRONG)`/`@Virtualize` reveal which methods the author
  considered sensitive. They are now removed as the final step before writing, after every pass and
  policy query has read them (metadata only; no frame impact). New options tune this: a global
  `keepObfuscationAnnotations` (`--keep-obfuscation-annotations`, Gradle `keepObfuscationAnnotations`;
  default off) keeps the whole group; `keepAnnotations` (`--keep-annotation`) names annotations to
  always keep and overrides every strip source; `stripAnnotations` (`--strip-annotation`) names extra
  annotations to remove. An annotation listed in both keep and strip is rejected.

## [1.11.1]

### Added

- Kotlin data-class `toString()` label stripping. A new opt-in `stripDataClassToString` option
  (`false` default; `--strip-data-class-tostring` on the CLI, `stripDataClassToString` in the Gradle
  DSL) neutralizes the original class- and field-name labels the Kotlin compiler bakes into a
  `data class`'s synthetic `toString()`. That text (`"Foo(bar=\u0001)"`) is an ordinary
  `invokedynamic` string-concatenation recipe constant, so renaming, call indirection and even string
  encryption leave it intact and the original model field names reappear verbatim the moment the
  string layer is read — a documented self-analysis leak. The pass (`StandardPassIds.DATA_CLASS_TOSTRING`,
  run before virtualization and string encryption) rewrites the recipe to keep only its control
  markers, so `toString()` concatenates the same field *values* in the same order with no labels
  (e.g. `"107"` for `Foo(bar=10, baz=7)`). It is tightly scoped — only `toString()Ljava/lang/String;`
  on a class that declares `component1`, only recipes carrying the generated `name=\u0001` shape (a
  hand-written `return "Player $n"` is left intact), and only bodies the policy allows — and touches
  neither the indy descriptor/stack shape (no frame recomputation) nor `equals`/`hashCode`/`componentN`/`copy`.
  Keep any class whose `toString()` output is parsed at runtime.
- Public-API package documentation. `package-info.java` package summaries now ship for the
  `obfaryn-api`, `obfaryn-annotations` and `obfaryn-transformer` public packages, so IDE package
  quick-documentation describes each extension-contract package. Documentation only; no API or
  behavior change.

## [1.11.0]

### Added

- Public control-flow-graph API. A read-only `ControlFlowGraph` (with `BasicBlock`, `ControlFlowEdge`
  and `EdgeKind`) under `com.peco2282.obfaryn.api.cfg` builds the basic-block/edge structure of one
  `MethodNode` — fall-through, (un)conditional jumps, `tableswitch`/`lookupswitch`, exception-handler
  edges, and explicit unreachable-block detection — without modifying the method. It is a
  generation-side structural tool (carrying no obfuscation policy), shared by Obfaryn's own passes and
  external recipes; `jsr`/`ret` methods are refused (`ofOrNull` returns `null`, `of` throws) rather
  than mismodelled. Additive: no existing API changes.
- Paper `ConfigurationSerializable` keep rules. `obfaryn-platform-paper` now preserves Bukkit's
  reflective serialization contract: for a `ConfigurationSerializable` type in the plugin's own
  packages it keeps the `public static deserialize(Map)` / `valueOf(Map)` method name Bukkit looks up
  by reflection, and keeps the class name unless the type carries an explicit `@SerializableAs` alias
  (an un-aliased type is stored in YAML under its own name). Field and other member names stay
  renameable. A new `keep-configuration-serializable` platform option (default `true`) disables it.
- Spring Boot `@Bean` method keep rule. `obfaryn-platform-springboot` now keeps the names of `@Bean`
  factory methods in the application's own classes. A `@Bean` method's name is the default id of the
  bean it produces, so renaming it breaks name-based lookup (`@Qualifier`, `getBean(String)`,
  `@DependsOn`, SpEL `@beanName`). A new `keep-bean-method-names` platform option (default `true`)
  disables it.
- Paper custom-event `getHandlerList` keep rule. `obfaryn-platform-paper` now keeps the
  `public static getHandlerList()` accessor of a custom `org.bukkit.event.Event` subclass in the
  plugin's own packages, which Bukkit invokes by reflection when registering the event; renaming it
  previously broke event registration. A new `keep-event-handler-list` platform option (default
  `true`) disables it.
- Gradle smoke-test task. A new `smokeTestObfuscatedJar` task runs the obfuscated JAR in a forked
  JVM so the real class loader verifies every class it loads and a configured entry point actually
  runs — an end-to-end execution check on the shipped artifact, complementing `verifyOutput`'s
  in-process bytecode verification. Configure it with a `smokeTest { mainClass = "..."; args = [...];
  jvmArgs = [...]; additionalClasspath = [...] }` block in the `obfaryn` extension. The task depends
  on `obfuscateJar`, runs `mainClass` against the obfuscated JAR plus the project's resolved
  `runtimeClasspath`, and keeps the original project JAR off that classpath so the run cannot fall
  back to the un-obfuscated classes; it is skipped when `mainClass` is unset (e.g. a library with no
  entry point). Being a smoke test, it exercises only the reachable path and does not establish live
  platform behavior.

## [1.10.0]

### Added

- Key-material splitting. A new `splitKeyMaterial` option (`false` default; `--split-key-material` on
  the CLI, `splitKeyMaterial` in the Gradle DSL) exposes a `KeyShardWriter`
  (`AssemblyContext.keyShards`) that disperses a shipped decryption-key resource across several XOR
  shards, so there is no single key resource to lift, and lets a provider codec bind the reassembled
  key to a runtime-context term so a decode lifted out of its normal flow or run headlessly recovers
  the wrong key. `false` is byte-identical. The standard pipeline ships no key resource of its own, so
  the flag is a seam for provider codecs (for example the paid-tier `pro:hardened-*` string, number
  and call protections); XOR reassembly is a weak base, the strength coming from the provider's
  runtime-context binding. Not secrecy by itself.

## [1.9.0]

### Added

- Execution-order key chaining. A new `chainedKeys` option (`off` default / `linear`;
  `--chained-keys` on the CLI, `chainedKeys` in the Gradle DSL) threads a hidden per-method `long`
  accumulator through each straight-line run of two or more string-decode sites, folding it into the
  stored key and XORing the live accumulator back at the call site. An in-order run decodes exactly as
  before; a decode lifted out of its flow (copied into a scratch program, or the decoder invoked
  headlessly) recovers the wrong key. `off` is byte-identical to builds without the option. The OSS
  accumulator mixes only per-build constants (a weak, constant-foldable base); the new `KeyChainMixer`
  extension point (`AssemblyContext.keyChain`) lets a provider fold real decoded values in so a later
  site's key cannot be recovered without decoding the earlier ones in order. Raises the cost of
  lifting a single decode; not secrecy, and removable by whole-program normalization. The cross-block
  `dominator` mode is reserved and not yet implemented.

## [1.8.0]

### Added

- Integrity key binding. A new `integrityKeyBinding` option (`off` default / `detect` / `key`;
  `--integrity-key-binding` on the CLI) can couple the signed integrity digest to the standard
  string-encryption key path. Under `key`, a whole-archive build digest is folded into every
  effective key through the existing key-mixer carrier, and a runtime `keySeed()` recomputes the same
  digest from the running JAR. Because the seed term is load-bearing — the stored key is
  `trueKey ^ secret` and the carrier holds `secret ^ D_build` — removing the integrity check or
  tampering with the archive leaves a wrong key and corrupts decryption, rather than being a single
  call an attacker can NOP out. `key` requires integrity keys and is bypassed under dry-run; `off` and
  `detect` are byte-identical to previous builds. This raises the cost of local, single-site reversal;
  it is not a secrecy or anti-tamper guarantee. Extension recipes read the active source from
  `AssemblyContext.keySeed` and fold it into their own keyed passes through the new `KeySeedSource`
  SPI. Number obfuscation uses inline arithmetic (no runtime key) and is unaffected.

- `obfaryn diagnose-set`, the N-artifact form of `diagnose`: given several artifacts' transformation
  reports (and optional mappings) and one original class/method, it lines up how each artifact of a
  release set treated that member (`applied` / `rejected` / `skipped` / `absent`) and marks a pass
  `DIVERGENT` when the artifacts that contain the member do not all give it the same status — the
  per-artifact counterpart of `residual-leak-scan --release-set`'s uniform-vs-partial name split.
  `--fail-on-divergence` exits non-zero for CI; `--json` emits the per-artifact cells. Like
  `diagnose`, it reads original names, so keep its inputs out of distributed artifacts.

- Readability stripping for Kotlin outputs. A new `null-check-message-strip` pass blanks the source
  identifiers the Kotlin compiler bakes into `Intrinsics` null checks (`checkNotNullParameter`,
  `checkNotNullExpressionValue` and siblings) and lateinit access errors
  (`throwUninitializedPropertyAccessException`), which otherwise survive renaming as plaintext
  parameter, expression and property names. Enable with `stripParameterNames` (Gradle, also under
  `metadata { }`) or `--strip-parameter-names` (CLI). It is opt-in because it changes those exception
  messages; keep classes that reflect on them. The Gradle `aggressive` profile now turns this on
  together with Kotlin metadata stripping (`stripKotlinMetadata = true`); the other profiles and all
  plain defaults leave both off. Stripping may break Keep-dependent reflection or
  `kotlinx.serialization`, so verify the result in the target runtime.

## [1.7.5]

### Added

- `obfaryn-bytecode` gains `InstructionEditor` for editing an existing method body: `snapshot(method)`
  (a stable instruction list to iterate while editing), `replace`/`prepend`/`remove`, and a `replace`
  overload taking a `BuiltMethod` that carries its `tryCatch` handler table across (via the new
  `BuiltMethod.insertBefore`), which hand-splicing `instructions()` mid-method would drop. The engine's
  own transformers (number, string, integer-arithmetic, call-indirection, constant-field,
  virtualization, VM lowering, integrity) now route through it in place of ad-hoc
  `instructions.insertBefore(...)/remove(...)/set(...)/insert(...)` over a `toArray()` snapshot. No
  behavior change; it consolidates the duplicated editing idiom and removes the latent dropped-handler
  footgun.

## [1.7.4]

### Added

- New `obfaryn consistency-check` subcommand: a post-build audit that reads several already-built
  artifacts (each an output JAR plus its `.mapping.txt`) and checks them against one another without
  rebuilding. It runs three checks — provenance digests match the JARs in the set, the same original
  identity maps to the same obfuscated name across mappings, and cross-artifact references resolve to
  members the referenced artifact actually ships (a static pre-check for `NoSuchMethodError` /
  `NoSuchFieldError`). Repeatable `--artifact JAR=MAPPING`; a whole-program assembly is audited by
  pairing each output JAR with its one shared mapping. Exits non-zero on any mismatch for CI gating;
  `--json` emits machine output. Reference resolution is conservative (a chain reaching a non-`Object`
  external supertype is given the benefit of the doubt). Like `diagnose`, it reads original names, so
  keep its inputs out of distributed artifacts.
- Gradle DSL: `profile = "..."` applies a named bundle of recommended defaults. Three
  platform-neutral profiles are built in — `minimal` (literal hiding only), `balanced` (renaming
  plus literal and integer-arithmetic obfuscation with output verification) and `aggressive` (strong
  protection with control-flow dispatch, call indirection and integer arithmetic). A profile is a
  baseline applied the moment it is assigned, so options set after it win; set `profile` first and
  override specifics. `registerProfile("name") { ... }` adds a named bundle (for example a
  platform-specific one supplied by a provider), resolved the same way; a built-in name cannot be
  redefined.

## [1.7.3]

### Added

- `integerArithmetic` / `--integer-arithmetic` now also diversifies the shift count of the six shift
  operators (`<<`, `>>`, `>>>` on `int` and `long`). It adds a multiple of the JVM shift-mask width
  (32 for int shifts, 64 for long shifts) to the count, which the shift masks away (`count & 0x1f` /
  `count & 0x3f`), so the result is identical. Like the existing add/subtract/XOR identities it
  transforms only the top operand, so operand evaluation order, side effects and JVM overflow are
  preserved and no operand is duplicated. Floating-point, multiplication, division and remainder are
  still left unchanged.

### Documented

- `docs/protection.md` (and its Japanese translation) now records the prelink ↔ call-indirection
  coupling: `prelinkCalls` requires `callIndirection`, the generated preparation entry and the
  `ProtectionRuntime` API are a matched pair (so a caller of `ProtectionRuntime.prelink` takes a
  compile-time `obfaryn-runtime` dependency), and a recipe that replaces how call sites are linked
  cannot be combined with this prelink.

## [1.7.2]

### Changed

- Integrity verification failures now distinguish the cause instead of a single "Missing integrity
  metadata" message. The `SecurityException` says explicitly when the anchor class's code source
  does not resolve to the sealed JAR — a non-`file` location, or a directory such as an
  exploded/unpacked plugin or a classes directory (as a server that side-loads plugins by a path
  other than their real JAR produces) — and reports that resolved code-source location, so an
  unverifiable launch path is no longer reported as if the JAR were tampered with or unsealed. When
  the JAR does open but carries no metadata, the message names which of `integrity.bin` /
  `integrity.sig` is absent.

## [1.7.1]

### Fixed

- `BuiltMethod.applyTo` now throws `IllegalStateException` on a second call instead of silently
  re-adding the exception-handler table (its instructions were already moved out), which had left
  dangling handlers. Build a fresh body per target method.
- `ClassHierarchy` closes the archives it already opened if its constructor fails on a later classpath
  entry (missing or not a readable JAR), so a rejected construction no longer leaks `JarFile` handles.
  Its KDoc also now states that the input classes are a construction-time snapshot.

## [1.7.0]

Supersedes `1.7.0-RC1`; the changes below are on top of that pre-release (see its section for
what it already shipped).

### Fixed

- Gradle assembly now honors each subproject's `obfaryn { classpath }`; previously those extra
  classpath entries were silently dropped during a multi-artifact assembly.
- Bridge generation no longer crashes when a `--classpath` entry is missing or is not a valid JAR;
  such entries are skipped, and unresolved lookups are cached so jars are not re-opened on each miss.
- CLI `--artifact-args` now rejects a duplicate entry for the same artifact ID and an ID that matches
  no `--artifact`, instead of silently keeping the last value or ignoring the entry.
- `verify-api-compatibility.py` no longer aborts a passing run when `abi-diff` writes unrelated noise
  to stderr, and reports an `abi-diff` crash as a crash rather than mislabeling it a breaking change.
- `verify-paper-live.py` error-line detection now matches Paper's actual console format
  (`[HH:MM:SS ERROR]:`, `[Server thread/ERROR]:`) instead of a literal `[ERROR]` that never matched.
- Package flattening now pins a package when a class references a same-package application class that
  is neither an input of this run nor relocated by an applied mapping, so a never-moved external
  application class no longer loses package-private access after the referrer is flattened.
- `diagnose --jar` now prints a warning when the mapping records no provenance source (an unverifiable
  mapping is surfaced instead of silently trusted); a present-but-mismatched source still fails.
- `residual-leak-scan.py` strips javap's own per-class metadata (temp path, size, checksum,
  "Compiled from") before the name-token search, so a temp directory or checksum can no longer be
  reported as a leaked original name.

## [1.7.0-RC1]

### Added

- New `obfaryn-bytecode` module: a standard-free, dependency-light ASM toolkit (instruction builder
  and DSL, annotation/subtype/descriptor helpers) usable on its own, with no dependency on any other
  Obfaryn module. The instruction builder and these helpers now live here.
- `obfaryn-bytecode` gains standard-free analysis helpers extracted from the engine: method size
  metrics (`MethodMetrics`, `realInstructionCount`/`branchCount`/`byteSize`), classpath-free
  data-flow method verification (`BytecodeVerifier`), cross-classpath hierarchy resolution
  (`ClassHierarchy`, with `commonSuperClass` for frame recomputation), method call-graph reachability
  (`methodCallClosure` keyed by `MethodRef`), and `ClassNode.uniqueMethodName`. Extension authors can
  use these directly without depending on the core engine.

### Deprecated

- The `com.peco2282.obfaryn.platformkit` copies of the instruction builder and its DSL
  (`InstructionBuilder`, `BuiltMethod`, `SwitchBuilder`, `buildMethod`, the receiver-lambda helpers),
  `ASMUtils`, `isAnnotatedWith`, the descriptor/internal-name helpers, and the `Map`/`Class`-based
  `isSubtypeOf` overloads are deprecated in favor of their `com.peco2282.obfaryn.bytecode`
  equivalents. The old names still compile (they forward to the new module) but will be removed in a
  future release; the `ReplaceWith` on each points at the new import. The context-aware `isSubtypeOf`
  overloads on `PlatformContext`/`ObfuscationContext` stay in `obfaryn-platform-kit`.
  Compatibility note: the former `com.peco2282.obfaryn.platformkit.asm` types (`InstructionBuilder`,
  `BuiltMethod`, `SwitchBuilder`) and `ASMUtils` are now Kotlin `typealias`es to the `obfaryn-bytecode`
  types, so they keep **Kotlin source** compatibility but not **Java binary** compatibility (there is
  no longer a class file at the old fully-qualified name); Java callers must import the
  `com.peco2282.obfaryn.bytecode` types directly. A `typealias` is source-only, so previously
  **compiled Kotlin binaries** that referenced the old names also need recompiling against this
  release; only Kotlin *source* stays compatible.
- `ClassNode.uniqueMethodName` in `com.peco2282.obfaryn.api.transformer` is deprecated in favor of
  the identical `com.peco2282.obfaryn.bytecode.uniqueMethodName`. The old name still compiles and
  forwards to the new module; its `ReplaceWith` points at the new import.

## [1.6.0]

### Security

- The install scripts no longer fetch and `eval`/execute a banner script from the mutable `main`
  branch, and they now verify the downloaded release archive against the release's published
  `SHA256SUMS` before installing (a mismatch aborts; a release without checksums warns and
  continues). The release workflow publishes `SHA256SUMS` alongside the `.tar.gz`/`.zip` assets.
- CI actions in the Qodana workflow (a job with `contents: write` and a token) are pinned to commit
  SHAs instead of mutable tags.

### Changed

- Budgeted body passes now run a post-transform verification gate: every method a pass changed (and
  every injected helper) is data-flow verified with ASM's `BasicVerifier` (recomputing maxs first),
  and a class whose transform produces invalid bytecode is rolled back with a
  `verify:invalid-bytecode` reason in the transformation report, instead of that bytecode reaching
  the output or failing in the consumer's JVM. Verification is hierarchy-agnostic, so it needs no
  classpath and never rejects a valid application reference type.
- String encryption recomputes stack-map frames on output (`requiresFrameRecomputation`), so a
  pluggable `StringEncryptionCodec` whose decryptor contains branches no longer has to hand-write
  `FrameNode`s; the bundled rolling/XOR codecs and the default number strategy are now assembled with
  the `InstructionBuilder` DSL.

### Fixed

- Public API: `MapPlatformOptions.names` returns a detached snapshot so a caller cannot remove a key
  through it; `annotationPolicy { }` snapshots its properties into an immutable policy; `NameMapping`
  round-trips a field whose name contains `(` and emits a format-version header when provenance is present.
- Renaming: generated class names avoid the Windows reserved device names (`con`/`prn`/`aux`/`nul`/…);
  `ReflectionScanner` resolves the `Class.forName`/`ClassLoader.loadClass` argument by dataflow, so it no
  longer keeps the wrong class and now covers `loadClass` and the three-argument `forName`.
- `InstructionBuilder.pushFloat`/`pushDouble` preserve negative zero; the virtualization verifier accepts a
  non-empty operand stack at `athrow`.
- API docs: the publish job no longer fails on a now-unused translation and auto-resyncs `catalog.json` on
  `main`; the SPI baseline fetch retries a transient Maven Central 429.
- Gradle: remote publishing-URL validation is deferred to the publish task (a release-only
  `secrets.properties` no longer breaks `test`); the wrapper pins `distributionSha256Sum`; the misleading
  `junit6`/`junit-bom` aliases that resolved to JUnit 5 are removed.
- Documentation corrections across the English and Japanese guides (prelink vs JVM linkage, budget
  rollback scope, `abi-diff` vs `diagnose` inputs, `findConstructor`, apply-mapping status, and more).

## [1.5.0]

### Added

- `obfaryn-platform-kit` gains a public `com.peco2282.obfaryn.platformkit.asm.InstructionBuilder`, a fluent
  builder for a single method body's ASM `InsnList` so extension authors can emit bytecode without juggling
  opcodes. A core layer maps 1:1 to instruction nodes (`insn`/`varInsn`/`methodInsn`/… plus `pushInt`/`loadThis`/
  `invokeStatic` and similar conveniences); a structured layer hides label bookkeeping for `lookupSwitch`,
  `tableSwitch`, `tryCatch` and the `ifThen`/`ifElse`/`whileLoop` helpers. `build()` returns a `BuiltMethod`
  bundling the instruction list and any `tryCatch` handler table, with `applyTo(methodNode)` to install both at
  once (ASM keeps handler tables on the `MethodNode`, not in the `InsnList`). `build()` is single-use; `buildCopy()`
  returns reusable `BuiltMethod` clones with instruction and handler-block labels remapped consistently. Kotlin gets
  a thin `buildMethod { … }` receiver DSL over the same builder; the builder is not thread-safe and performs no
  stack validation.

## [1.4.0]

### Added

- `deobfuscate-stacktrace` now also restores exception class names in `Exception in thread …`, `Caused by:` and `Suppressed:` lines, handles frames that carry a class-loader or module prefix (`at app//a.b.c(...)`), and reads the trace from standard input when no file (or `-`) is given. Class names inside free-text messages and ambiguous method names are left as they are.
- `scripts/performance/size_gate.py` is a deterministic output-size regression gate that runs in CI: it protects the
  synthetic tick workload (fixed seed, with and without prelink) and fails when uncompressed class bytes grow more than
  2% beyond `scripts/performance/size-baseline.json`. Rerun with `--update` after an intended change. It covers one
  workload, not every program.
- `scripts/verify-paper-live.py` runs an obfuscated probe plugin on a **real Paper server** (downloaded and
  SHA-256 verified; `--accept-eula` is required and is your acceptance of the Mojang EULA) and compares it with
  the unobfuscated plugin: the renamed listener receives a real `ServerLoadEvent`, a scheduler task runs, a
  console command reaches the plugin's executor, the bundled config is read and string/number results match.
  A second probe uses `paper-plugin.yml` with a bootstrapper that registers a Brigadier command in Paper's
  bootstrap phase. Verified on Paper 1.21.1 and 1.21.11 with JDK 21. It uses two small probe plugins and no player, so it is not a
  general compatibility guarantee, and it is a manual check, not part of CI.
- `scripts/performance/compare.py` compares two benchmark `results.json` files (`run.py`,
  `virtualization.py`, `encryption.py`) across commits using host-normalized ratios and deterministic
  sizes only, and exits non-zero when a ratio or size rises beyond its tolerance (exit 2 when the runs are
  not comparable). A local/manual tool, not a CI gate; see docs/performance.md.
- A **protection-strength evaluation framework** that weighs a candidate strength feature's measured
  cost against the recovery cost it imposes on an analyst, so features are justified by evidence
  rather than apparent complexity. It adds a methodology guide
  ([docs/strength-evaluation.md](docs/strength-evaluation.md), [日本語](docs/strength-evaluation.ja.md))
  and a reusable evaluation-record template under `docs/experiments/`, plus two scripts:
  `scripts/strength-cost-card.py` composes a feature's cost axis (steady-state, cold-start,
  allocation, output size, engine-process cost) into one provenance-tagged card from the existing
  `scripts/performance/` `results.json` files — running no benchmark and emitting no composite score —
  and `scripts/strength-evaluation-check.py` is a pre-merge/CI gate (exit 0/1, like `abi-diff`) that
  verifies a feature's evaluation record exists and every required section is filled. `run.py` now
  reports cold-start as its own ratio and records per-case output JAR size (results `schemaVersion` 3).
- Experimental opt-in `--experimental-reflection-scan` (core `ObfuscationConfig.experimentalReflectionScan`)
  warns when a `Class.forName` / `ClassLoader.loadClass` name is built dynamically (not a clean
  literal) yet carries a constant application-package fragment — a dynamic reference that renamed
  classes will not match at runtime. It is a heuristic with possible false positives, so it is off
  by default and keeps nothing automatically; the advisory points to an explicit keep or a renaming
  exclusion for the affected classes.

- A build warning when a renamed **application** class's original name survives verbatim in a
  retained text resource (a `plugin.yml`/`bukkit.yml` `main:`, a Spring bean `class=`, a
  logging-config appender, or a hand-maintained registry a `kotlin-reflect` lookup resolves by the
  original name). Resources are never class-name-rewritten, so such a reference dangles once the
  class is renamed; the warning names the resource and class so the author can add a keep rule or
  exclude the resource. This is one of the keep-rule boundaries
  [docs/semantic-validation.md](docs/semantic-validation.md) documents. It is scoped to application
  classes that actually changed name and matches the whole dotted name on identifier boundaries, and
  it warns rather than keeps — the surviving name may be intentional or a false positive.

### Fixed

- A cross-artifact assembly now writes each artifact's virtualization report (`virtualizationReport`, or `<output>.virtualization.json` beside the JAR under strong protection, as a single run does), including methods skipped at build time. It is published together with the JARs, so a failed run leaves none behind.
- A cross-artifact assembly now reports, per artifact, the methods that a virtualization selector matched but that cannot be virtualized (`Skipped: Cannot virtualize …`) in `ELIGIBLE` mode, and names the artifact when `STRICT` mode aborts. Before, the skipped methods were silently dropped from the diagnostics.
- A cross-artifact assembly now rejects an invalid `flattenPackages`/`targetPackage` combination before any work, and reports the removed-invalid-JAR-signature and `STRIP` Kotlin-metadata warnings per artifact, as a single-artifact run does. The checks are shared with the single-artifact path.
- A cross-artifact assembly now refuses a Multi-Release JAR whose versioned classes could refer to a class that the whole program renames, exactly as a single-artifact run does. Before, the versioned classes were copied unchanged and failed at run time. The check is shared with the single-artifact path and names the offending artifact.
- A cross-artifact assembly now rewrites each artifact's Kotlin `*.kotlin_module` file with the global rename. Before, the file kept the
  original package-facade class names, so Kotlin consumers and `kotlin-reflect` could not find top-level declarations of a renamed artifact.

### Changed

- **Single-artifact `obfuscate` now stages its JAR and mapping too.** The output JAR is written and
  verified to a temporary file beside the destination, then published together with the mapping (the
  mapping records the JAR's digest); a failure while writing, verifying, sealing or writing the mapping
  restores the previous output and mapping instead of leaving a partial JAR or a JAR without its mapping.
  Best-effort (no locking; a killed process can leave `.obfaryn-*` temporary files). Transformation and
  virtualization reports are still written beforehand and are not part of this step.
- `obfaryn assemble` and the Gradle `obfuscateAssembly` task now **print each artifact's diagnostics**
  (for example a renamed class's original name surviving in a resource, and the whole-program rename's
  warnings), prefixed with the artifact id (`WARNING: [api] ...` on stderr; Gradle `warn` log). They were
  already collected in `AssemblyResult.warnings` but never shown.
- **Assembly output is now staged and published together.** Each artifact JAR is written and verified to a
  temporary file beside its destination; only when all succeed are the destinations replaced, and a
  failure (including in an `OutputProcessor.afterWrite`) restores the previous files and removes new ones,
  so a mid-run failure no longer leaves a mix of old and new JARs. Best-effort: no locking, and a killed
  process can leave `.obfaryn-*` temporary files. The cross-artifact mapping and each artifact's `transformationReport` are part of the same set, so a failed
  run leaves no mapping or report from it. `AssemblySession` takes an optional `mappingOutput`; the CLI and
  Gradle plugin pass it instead of writing the mapping afterwards.
- Output JARs are written at **maximum deflate compression** (`Deflater.BEST_COMPRESSION`) instead of
  the JDK default level — a smaller output with no effect on class semantics or reproducible-build
  byte-stability. Measured gain over level 6 is small (about 0.1–0.2% on the JARs tried, at most tens of
  milliseconds), so no level option is offered. See docs/performance.md for which output-size growth is inherent to the transforms
  (bounded by the structural budgets) versus safely reducible.
- The opt-in `--experimental-reflection-scan` now **follows the `Class.forName`/`ClassLoader.loadClass`
  name argument's dataflow** instead of scanning a straight-line literal window. It detects a constant
  application-package fragment whether javac compiled the concatenation to a `StringBuilder` chain
  (Java 8) or a `makeConcatWithConstants` site (Java 9+, whose constants are bootstrap arguments
  invisible to a literal scan) or read it from a `static final String`, and it no longer warns on an
  application-package literal that merely sits near the call without flowing into its argument. Still
  opt-in and warn-only — nothing is kept automatically.
- The cross-artifact **assembly path (`AssemblySession`) now resolves keep rules exactly as
  single-artifact `obfuscate` does**, closing silent divergences: method/field `@NoObfuscation` keeps,
  the `excludeClasses`/`excludeRenaming`/`excludeResources` regexes, and keeping non-application
  (bundled-library) classes out of the global rename unless Kotlin metadata is being stripped. It also
  runs the full reflection scan (application roots + the experimental dynamic-scan flag) instead of
  the degraded form. `AssemblyResult` gains a per-artifact `warnings` channel (defaulted, so existing
  Kotlin source that constructs it keeps compiling; callers compiled against the previous JVM
  constructor descriptor should recompile) carrying the reflection-scan advisories, kept-service-registration
  diagnostics, the resource-reference warning above, and the whole-program rename pass's own warnings
  — the counterpart of `ObfuscationResult.warnings`. The single cross-artifact mapping now also
  carries one `MappingSource` per output artifact (identifier = `stableId`, digest of that JAR), so a
  later apply-mapping run can detect a stale build of any one artifact, and each module's
  `config.transformationReport` is written (that artifact's body passes; the global rename is one
  whole-program pass, not part of any single artifact's report).
- `obfaryn diagnose` now ends with per-finding **provenance and specific levers** instead of a
  single generic bisect hint. For each pass that touched the queried method it states what the
  recorded status means (e.g. an `applied` pass is a suspect for a post-obfuscation fault; a
  budget `rejected` pass rolled the method back to its original bytecode and so is not the cause)
  and names the exact setting to change — the pass's own `--disable-feature`/`--exclude-virtualization`
  option scoped to the class as an anchored regex, `--control-flow-mode none`, the relevant budget
  lever, or removing the annotation/feature-policy that skipped it. `--json` gains a `suggestions`
  array (`pass`, `status`, `reason`, `provenance`, `levers`).
- Virtualization no longer aborts the whole run when a selected, eligible method's encoded VM
  program overflows the 65535-char constant-pool limit. In `--virtualization-mode eligible` it skips
  that method (keeping its original bytecode) and reports it as a warning with an `oversizeSkipped`
  metric; in strict mode it still fails, but with an actionable message naming the methods and the
  limit instead of a bare internal error. These build-time skips now also appear in the
  virtualization JSON report (`--virtualization-report`) as a `skipped` array (each with
  `identity`, `code` `OVERSIZE_PROGRAM` and `detail`) plus a `skippedCount`, so the report reflects
  what was actually virtualized, not only pre-transform eligibility.
- Output verification failures now distinguish an unresolved type (a dependency missing from
  `--classpath`, surfaced during frame computation — not invalid output) from genuinely invalid
  emitted bytecode. Both name the offending class; the former points to `--classpath`, and both
  list the run's active non-standard transformer passes as the likely source so extension authors
  know where to look. All write paths report the same suspect passes: the standard `Obfuscator`
  (single- and multi-artifact) and the standard-free `TransformationEngine` that an API-only
  external recipe drives directly.

## [1.3.0]

### Added

- `diagnose` CLI command joins a build's rename mapping and transformation report to explain, for
  one original or obfuscated class/method, which reporting passes touched it, how (applied /
  rejected-rolled-back / skipped) and why, with a bisect hint. `--jar` verifies the mapping's
  provenance against the output so a mismatched build is caught; `--json` emits machine output.
- `abi-diff` CLI command compares the public/protected surface of a previous output JAR and the
  current one and reports members a consumer compiled against the previous JAR would lose — a
  rename, a dropped or hidden member, or a changed JVM descriptor — as breaking, and additions as
  compatible. Exits non-zero on any break for CI gating; `--json` emits machine output.
- Obfuscation warns when a `META-INF/services` registration pins an application provider class
  (kept unrenamed so `ServiceLoader` still resolves it), naming the resource, the pinned class and
  how to let it rename (exclude the resource).

### Fixed

- `obfaryn --version` reports the built version from the jar manifest instead of a hard-coded
  `1.0.0`.
- `forge` platform provider also recognizes `@SubscribeEvent` under
  `net.minecraftforge.eventbus.api.listener`, where `net.minecraftforge:eventbus` 7.x relocated it
  from `net.minecraftforge.eventbus.api`. Mods built against eventbus 7.x previously had their
  event handler methods virtualized/renamed like ordinary methods instead of kept verbatim.

## [1.2.0]

### Added

- Apply mappings from separately obfuscated dependencies with CLI `--apply-mapping`, Gradle
  `appliedMappings`, or core `ObfuscationConfig.appliedMappings`. Class, method, field and package
  assignments are reused so independently shipped artifacts link using their obfuscated names.
  Mapping provenance tracks contributing artifacts; stale or conflicting mappings are rejected.
  See the README's apply-mapping section for requirements and limitations.
- Minecraft mod platform providers in the self-contained `obfaryn-platform-mc-mod` extension:
  `fabric`, `forge` and `neoforge`. Providers detect loader descriptors or entrypoint markers,
  preserve loader entrypoints/resources, and keep Forge/NeoForge event handlers and their callees
  out of virtualization. This does not establish compatibility with every mod or loader version.
- Public mapping utilities: `NameMapping`, `MappingSource`, `MappingFormat` and `MemberKey.of`.
  Mapping rendering includes package assignments and optional provenance comments.
- Japanese API documentation with an English/Japanese language selector, plus worked API and
  platform-extension examples.
- `scripts/audit-distribution-leaks.py` checks final JARs for accidentally packaged mapping and
  transformation-report sidecars. Installed-CLI checks cover apply-mapping and all three Minecraft
  mod providers; these checks are also included in the verification workflow.

### Changed

- Existing string encryption mixes keys across generated classes. Numeric encodings and indirect
  call bootstrap layouts vary by build; indirect call metadata is packed, and dispatcher state is
  masked and rekeyed across control-flow edges. These changes alter generated output, including
  output produced with a seed used by an earlier version; they do not guarantee resistance to
  recovery or unchanged runtime performance.
- Updated the build toolchain and dependencies, including Gradle 9.9.1, Kotlin 2.4.21 and Dokka
  2.3.0. Library and CLI bytecode still target Java 8; the Gradle plugin still targets Java 17,
  and repository builds require JDK 21.

### Fixed

- Private/static method renaming no longer selects a name and descriptor that intercept an
  inherited method reference through a subclass, preserving the original call target.
- Shell completion suggests lowercase `bash` and `zsh` names.

### Upgrade notes

- Recompile applications or extensions that embed the Kotlin/JVM configuration API against
  `1.2.0`. Adding `appliedMappings` changes `ObfuscationConfig` constructor and generated `copy`
  JVM signatures; binary compatibility with previously compiled consumers is not guaranteed.
  Keep the Obfaryn modules used by an embedding application on the same version.
- Keep mappings paired with the output artifacts from the same run. Apply-mapping requires the
  corresponding obfuscated dependency artifacts on the classpath; it does not merge their code
  into the input.

## [1.1.0]

Supersedes `1.1.0-RC1`; the changes below are on top of that pre-release (see its section for
what it already shipped).

### Fixed

- Cross-artifact assembly (`assemble` / `AssemblySession`) silently diverged from single-artifact
  `obfuscate` on two points, now aligned: (1) `AssemblyContext.protectInput` was a no-op and
  `OutputProcessor.afterWrite` was never called (only `beforeWrite`) — `protectInput` is now an
  overwrite guard that rejects any package input resolving to an artifact output, and `afterWrite`
  runs per artifact after each JAR is written in Phase C, so a platform-supplied package behaves
  the same as under `obfuscate`; (2) `assemble` hardcoded the standard recipe and silently dropped
  `--package`/`--no-default-package` passed in `--artifact-args` — `AssemblyModule` now carries
  per-artifact `packageIds`/`noDefaultPackage` and builds each artifact's body pipeline from them
  (session-wide renaming is unchanged). See [docs/assembly.md](docs/assembly.md).
- `JarWriter` now emits parent package directory entries before classes and resources, so
  class-loader package/resource scanning (e.g. Spring component scanning over the output JAR) keeps
  working; previously directory entries were omitted and a scan over a directory-less JAR found
  nothing. Reproducible mode still sorts entries and zeroes timestamps; JAR signature resources are
  still dropped. Covered by `JarWriterTest`; a networked `scripts/verify-springboot-runtime.py`
  check exercises a real Spring Boot app. See [docs/semantic-validation.md](docs/semantic-validation.md).
- Spring Boot platform (`obfaryn-platform-springboot`) now preserves `@ConfigurationProperties`
  binding contracts: a `@ConfigurationProperties` class keeps its name and public member names, and
  a `@ConfigurationProperties` factory method keeps its name and the public members of the type it
  returns, so relaxed property binding against the transformed application still resolves. Covered
  by `SpringBootPlatformTest`.
- Platform extension jars (`obfaryn-platform-paper`, `obfaryn-platform-springboot`) are now
  self-contained: each bundles the `obfaryn-platform-kit` classes it uses, so the published jar
  loads through the CLI's extension classloader without `platform-kit` also on the classpath. A new
  `scripts/verify-springboot-extension.py` loads the self-contained Spring Boot provider with the
  installed CLI and verifies its VM exclusions end to end.
- `scripts/verify-custom-extension.py` and `scripts/verify-jdk-matrix.py` are now repeatable —
  re-running them no longer fails on state left by a previous run.

### Added

- `LICENSE-EXCEPTION` (the Obfaryn Output and Runtime Exception): Obfaryn embeds and generates
  runtime code (the `obfaryn-runtime` templates, the verifier, virtualization, prelink/linkage,
  call-indirection and literal-decoder code) into the JARs it produces, which under MPL 2.0's
  file-level copyleft could otherwise encumber a user's obfuscated output. The exception is an
  additional permission letting users distribute that embedded/generated code inside their output
  under terms of their choosing, without the output or their own code becoming MPL-covered.
  Distributing Obfaryn itself stays under the MPL. Documented in README.md/README.ja.md.
- `PlatformConfiguration.keepClassNameAndPublicMembers(name)`: preserves a class name plus its
  public method and field names, for JavaBean-style types whose public property names are an
  external contract while private members may still be renamed. Additive — the default delegates to
  `keepClass`, so existing `PlatformConfiguration` implementations keep compiling.
- `GsonDtoCompatibilityTest` (`obfaryn-standard`) and a strengthened `SerializationCompatibilityTest`:
  assert that an external serialization schema does not follow obfuscated JVM names under full
  class/method/field renaming. The kotlinx.serialization test now checks the complete JSON text
  (including an explicit `@SerialName`) and requires DTO fields to be renamed; the Gson test shows
  `@SerializedName` keys staying stable while the underlying JVM fields and classes are renamed,
  verified through the transformed JAR only. See [docs/semantic-validation.md](docs/semantic-validation.md).

## [1.1.0-RC1]

### Fixed

- `scripts/report-summary.py`'s `near_limit` ignored `growthAllowanceInstructions` and compared
  against each method's size entering the *current* pass instead of its cumulative pre-pipeline
  size, so it could disagree with `BudgetedPass.kt`'s own rejection rule in both directions: for a
  small method, the allowance usually dominates and raises the true growth limit far above the
  configured percentage, so omitting it over-reported "near limit"; for a method already grown by
  an earlier pass, comparing against that pass's own input instead of the run-wide baseline
  under-reported cumulative growth toward `maxAddedInstructions`. Fixed to mirror the engine's
  formula exactly, with boundary-case coverage added to `--self-test`. See
  [docs/protection.md](docs/protection.md).


- `StandardPackage`: virtualizing (`--virtualize-method`/`virtualizeMethods`) a method whose body
  references any class outside the input JAR's own classes — practically any JDK API call —
  failed obfuscation outright with an opaque `NoSuchMethodError`/`NoSuchFileException` from
  `BridgeRegistry`. Caused by `context.classpath + context.input`: since `java.nio.file.Path`
  implements `Iterable<Path>`, Kotlin resolved that `+` to the `Iterable` overload and silently
  exploded the single input-JAR path into its filesystem segments instead of appending it whole.
  Fixed by forcing the single-element-list overload. Added
  [`VirtualizationExternalClasspathTest`](obfaryn-standard/src/test/kotlin/com/peco2282/obfaryn/core/VirtualizationExternalClasspathTest.kt),
  which exercises the full `Obfuscator` facade (the existing `Virtual*Test` unit tests construct
  `VirtualizationTransformer` directly or use analyze-only mode, neither of which hits this path).
  See [docs/protection.md](docs/protection.md).

- `scripts/compatibility/run.py`: the pinned-commit checkout only ran inside the
  `current != project['commit']` branch, but the preceding `git clone --no-checkout` never
  populates the working tree regardless of which commit `HEAD` already points at. When a pinned
  commit happens to equal the clone's default-branch tip (true for `kotlinpoet` at the time it was
  added), the checkout step was skipped entirely, leaving the directory empty and the next step
  failing with a missing `gradlew`. Fixed by always running `git checkout --detach` after ensuring
  the commit is fetched; only the (cheap, idempotent) fetch stays conditional. Also added a
  per-project `expectedSkipped` field so a project whose own suite has legitimate
  environment-gated skips (like `kotlinpoet`'s `TypesEclipseTest`) does not need to fake a global
  "zero skips" policy that was really only ever true for JOML and colormath by coincidence.

### Added

- Third compatibility-matrix project: `kotlinpoet` (Square, Apache 2.0, JVM target of a Kotlin
  Multiplatform project) in `scripts/compatibility/corpus.json`, alongside JOML and colormath.
  Diversifies the corpus with a code-generation library (annotation/generics-heavy public API)
  distinct from JOML's numeric math and colormath's color conversion. 1011 tests, 0 failures; 40
  skips are the upstream suite's own environment-gated `TypesEclipseTest` cases, present
  identically in the unobfuscated build (`expectedSkipped` in corpus.json) -- not a regression.
  Added to the CI compatibility matrix (`.github/workflows/verification.yml`) and `AGENTS.md`.
- `scripts/analyze-recoverable-structure.py`: added a second, decompiler-based section alongside
  the existing javap-level one -- downloads and checksum-verifies CFR from Maven Central (cached;
  the section is omitted, not a failure, when offline), decompiles both JARs, and checks the same
  string/numeric literals against CFR's reconstructed source text plus the decompiled
  character-length of the methods call indirection and virtualization touch. Evidence about CFR
  0.152 specifically, not decompilers in general -- see [docs/protection.md](docs/protection.md).
- `scripts/performance/process.py`: measures the obfuscation process's own resource footprint --
  wall-clock time, user/system CPU time, peak resident set size, and GC count/pause time via GNU
  `time -v` and `-Xlog:gc` -- as distinct from `PipelineExecutor`'s existing per-pass
  `elapsedNanos`, which only covers time inside `transform()` calls. See
  [docs/performance.md](docs/performance.md).
- `CoroutineCompatibilityTest` (`obfaryn-standard`): `kotlinx.coroutines` compatibility through the
  full obfuscation pipeline -- suspend-function state spilled across suspension points, exception
  propagation out of a suspended call chain, structured-concurrency cancellation, and
  `async`/`awaitAll` composition. No keep rule needed; a continuation's own fields/methods are
  reached by the compiler's generated bytecode, not by name.
- `SerializationCompatibilityTest` (`obfaryn-standard`): `kotlinx.serialization` compatibility
  through full class/method/field renaming -- a `@Serializable` data class round-tripped through
  `Json.encodeToString`/`decodeFromString`. The generated `$serializer` calls the data class
  directly in bytecode, not by reflection, so no keep rule is needed for it either. The
  kotlinx.serialization compiler plugin is loaded through an isolated classloader pinned to a
  Kotlin compiler version it is actually published for, via a new `serializationCompiler` Gradle
  configuration in `obfaryn-standard/build.gradle.kts` (the module's own
  `kotlin("compiler-embeddable")` resolves to a newer version the plugin does not support yet).
  See [docs/semantic-validation.md](docs/semantic-validation.md).
- `FuzzDifferentialTest` (`obfaryn-standard`): seeded fuzz testing over JVM-spec-valid generated
  Java source (never raw bytecode) covering arithmetic, branches, loops, arrays, exceptions,
  method calls, a small class hierarchy and numeric conversions, run through a representative
  combined pipeline (string/number obfuscation, control flow, call indirection + prelink, integer
  arithmetic, one virtualized method). Reproducible (`OBFARYN_FUZZ_SEED`), scalable
  (`OBFARYN_FUZZ_CASES`), and a divergence is minimized and saved under `build/fuzz-failures/` for
  turning into a permanent regression test.
- `scripts/verify-jdk-matrix.py`: runs one obfuscated artifact (Obfaryn itself still builds with
  JDK 21 only) under every JDK installed on the host, validating only execution, not Obfaryn's own
  build requirements.
- `.github/workflows/verification.yml`: new weekly/manual `fuzz-testing` (200 cases weekly, a
  `fuzz_cases` manual-dispatch input for a much longer on-demand run) and `jdk-matrix` (JDK
  8/17/21/25) jobs, alongside push/PR's existing small fixed-size fuzz run.
- `scripts/analyze-recoverable-structure.py`: a decompilation-resistance inventory, measuring
  (via the JDK's own `javap`, not a specific third-party decompiler) which original class/method/
  field names, string literals and numeric literals survive verbatim in an obfuscated JAR's class
  files, plus bytecode-level indicators for control flow, call indirection and VM virtualization.
  See [docs/protection.md](docs/protection.md).
- `scripts/report-summary.py`: `generatedHelpers`/`appliedReasons` distinguish a newly injected
  method or helper class from an existing method changed in place.
- `obfaryn-benchmarks`: a new JMH module measuring one transformation pass's isolated per-call
  overhead (string encryption, number obfuscation, lightweight control flow, call indirection,
  prelink) against the same unobfuscated method, plus a direct-call/`MethodHandle`/reflection
  comparison, and VM-virtualization overhead on 4 instruction shapes (an ordinary method call,
  array access, allocation, exception handling) beyond the dispatch-heavy/tiny-plumbing pair
  `scripts/performance/virtualization.py` already isolates with multi-fork percentiles.
  Deliberately independent of `scripts/performance/run.py` and `virtualization.py` (whole tick
  workload and VM-dispatch percentiles/variance respectively; neither measures a single pass's
  steady-state per-call cost). See [docs/performance.md](docs/performance.md), including a known
  Gradle/JMH-plugin classpath issue worked around by running the built `jmhJar` directly.
- `PipelineExecutor` now records each pass's wall-clock duration as an `elapsedNanos` metric on
  its `TransformerReport`; `scripts/report-summary.py` surfaces it as `elapsedMillis` per pass and
  `total.elapsedMillis` in its JSON/text/HTML output, so an existing transformation report shows
  where obfuscation time went without re-running anything.
- `scripts/performance/environment.py`: shared OS/CPU/git-commit metadata, now included in
  `run.py` and `virtualization.py`'s `results.json` (`os`, `cpu`, `cpuCount`, `gitCommit`,
  `measurements`), so a benchmark result can be traced back to the machine and commit that
  produced it.
- `ReflectionScanner` now also recognizes `MethodHandles.Lookup.findStatic`/`findVirtual`/
  `findSpecial`/`findGetter`/`findSetter`/`findStaticGetter`/`findStaticSetter`/
  `findVarHandle`/`findStaticVarHandle` calls with a literal `(Class refc, String name, ...)` pair
  (and `findConstructor(Class refc, MethodType type)`, which has no name argument, by its literal
  receiver class alone) and protects the resolved member, the same way it already protected `Class.getMethod`/
  `getDeclaredMethod`/`getField`/`getDeclaredField`. Previously, a method or field reached only
  through `MethodHandles.Lookup` by name could be renamed out from under a correct, unprotected
  call, breaking at runtime with no warning. An unresolved lookup now reports a warning instead of
  silently widening or narrowing the keep set. See [docs/protection.md](docs/protection.md).
- `JavaAdvancedConstructsDifferentialTest` and `KotlinAdvancedConstructsDifferentialTest`
  (`obfaryn-standard`): differential coverage, run through the full transformation pipeline, for
  constructs the existing stateful fixtures did not exercise — sealed interfaces/classes with
  pattern-matching/exhaustive `switch`/`when`, `invokedynamic` lambdas and method references,
  `MethodHandle`/`VarHandle`, `ServiceLoader` with a packaged `META-INF/services` provider file,
  try-with-resources suppressed-exception ordering, `volatile`/`Atomic*` state, `object`
  singletons, companion-object factories, inline functions, extension functions with out-of-order
  named arguments, and `enum.entries`.
- `scripts/install.sh` (Linux/macOS) and `scripts/install.ps1` (Windows): install the CLI from a
  GitHub Release archive, symlink/PATH-wire the launcher, and (bash) install the `obfaryn
  completion bash` script automatically.
- `.github/workflows/release.yml`: on a `v*` tag, builds `:obfaryn-cli:distTar`/`distZip`, runs
  `scripts/verify-cli-distribution.py` against `installDist`, and attaches both archives to a
  GitHub Release.
- `obfaryn-cli`'s `distTar` is now gzip-compressed (`obfaryn-<version>.tar.gz`), matching what the
  install scripts expect; `distZip` was already available from the `application` plugin.
- `install.sh`/`install.ps1` show colored status output; `install.sh` also shows curl's real-time
  `--progress-bar` download progress on a TTY, falling back to silent when piped.
- `docs/assets/obfaryn-logo.png`: the project logo, now at the top of README/README.ja.md.
- `scripts/banner.sh`: an animated ASCII logo banner (static fallback when not an interactive
  color terminal); `install.sh` sources it from the local checkout or fetches it from the repo
  when piped (`curl | bash`), and shows it before installing.
- `.github/workflows/release.yml` also accepts `workflow_dispatch` with a `tag` input, to
  (re)build and attach assets to an existing tag's release without moving the tag. A tag checked
  out from before the `distTar` gzip-compression change (above) would otherwise only produce a
  plain `.tar`; the workflow now gzips it itself so `obfaryn-*.tar.gz` is always attached.
- Root `build.gradle.kts` aggregates every published module's Dokka output into one HTML API
  reference (`./gradlew dokkaGeneratePublicationHtml`); `.github/workflows/docs.yml` publishes it
  to GitHub Pages on every push to `main` and on tags, linked from README/README.ja.md.
- `obfaryn-platform-kit`: Kotlin extension functions for writing a `Platform` without working
  directly against raw ASM types or hand-written `(owner, name, descriptor)` triples —
  `isSubtypeOf`/`isAnnotatedWith` (string- and `Class<*>`/reified-based), `methodCallClosure` for
  propagating a hot-path classification to whatever a seed method calls, `Class<*>`/`Method`/
  `Constructor`/`Field` → descriptor/`MemberKey` conversions, and matching `PlatformConfiguration`
  overloads (`keepMethod`/`keepField`/`keepConstructor`/`excludeMethodFromVirtualization`) that take
  a real reflected member. `platforms/paper` is rewritten against it with no behavior change.
- `platforms/springboot` (`obfaryn-platform-springboot`): obfuscation support for Spring Boot
  applications, detected from an `@SpringBootApplication` class or a `META-INF/MANIFEST.MF`
  `Start-Class` attribute (no Spring Boot/Framework jars required on the classpath; a Spring Boot
  executable jar's nested `BOOT-INF/classes`/`BOOT-INF/lib` layout is not unpacked — point it at an
  already-exploded set of classes or a plain, non-fat jar). Protects `@Scheduled`/`@EventListener`/
  `@Async` methods and the application's `main` method, plus whatever they call, from
  virtualization.
- `ConcurrencyAndLanguageDifferentialTest` (`obfaryn-standard`): a differential regression that
  applies the combined strong configuration to a Java fixture and compares original vs. transformed
  behavior for constructs the existing stateful fixtures did not exercise — deep/mutual recursion,
  multidimensional array identity (shallow `clone`, `copyOf`, shared/detached rows, `deepHashCode`),
  `enum` constant-specific bodies with `switch`/`values`/`valueOf`, interface default-method diamond
  dispatch, `synchronized` sections, and multithreaded contention over `ConcurrentHashMap.merge`/
  `AtomicLong`. The concurrent scenario asserts equality plus the interleaving-independent invariant
  that no increment is lost, never order/log equality. Documented in
  `docs/semantic-validation.md` (and `.ja.md`).
- `.github/workflows/verification.yml`: the synthetic `tick-benchmark` job now also runs on the
  weekly `schedule` (not only manual dispatch), always uploads the machine-readable
  `build/performance/` results (`if: always()`), and accepts `workflow_dispatch` inputs
  (`strict_performance_gate`, `max_p99_ratio`, `max_extra_bytes_per_tick`) that opt into
  `scripts/performance/run.py`'s regression gate. The gate stays off by default so shared-runner
  timing noise does not fail the job; enable it only on a dedicated/quiet runner.
- `scripts/performance/virtualization.py` + `scripts/performance/VmBenchmark.java`: a reusable
  microbenchmark isolating the interpreter cost of method virtualization. Both jars run through the
  engine with every ordinary pass disabled, so the only difference is whether the measured method is
  virtualized. Measures a dispatch-bound (`hot`) and an invocation-bound (`tiny`) target against the
  original, reporting cold/warm percentiles, per-call allocation and a behavioral-equivalence
  checksum, into machine-readable `build/performance-vm/results.json`. A new `vm-benchmark` job in
  `verification.yml` runs it on manual dispatch and the weekly schedule and uploads the results
  (published without a CI gate; fixed-host gating is available via `--max-p99-ratio`).
- `docs/performance.md` (+ `.ja.md`): documents both performance benchmarks, the measured
  virtualization overhead characterization (≈14× dispatch-bound, ≈2.3× invocation-bound on JDK 21,
  host variance ≈ ±9%), and why two prototyped protection-neutral interpreter micro-optimizations
  were measured and then not adopted (no change distinguishable from host noise). The VM template is
  unchanged.

- `scripts/report-summary.py`: aggregates a schema version 2 transformation report into a
  protection-application summary (per-pass applied/skipped/rejected counts, rejection-reason
  histograms, aggregate instruction growth, and committed methods near a structural limit),
  optionally folding in the `--report` summary JSON and input/output JAR sizes. Emits human-readable
  text, a machine-readable `--json` summary and a self-contained, theme-aware `--html` report, and
  states plainly that application rate is not analysis difficulty. `--self-test` runs built-in checks
  (wired into the `tests` CI job). Documented in `docs/protection.md` (and `.ja.md`).

### Changed

- Transformation report JSON is now schema version 2: each method row adds `growthPercent`
  (`outputInstructions * 100 / inputInstructions`, or `-1` for a generated helper/initializer with
  no input body) and `appliedConstraints` (the structural budget actually in effect for that method:
  `maxInputInstructions`, `maxInputBranches`, `maxAddedInstructions`, `maxGrowthPercent`,
  `growthAllowanceInstructions`, `maxOutputCodeBytes`, or `null` for a non-body-budgeted pass). The
  limits were previously only surfaced indirectly through a rejection reason. `MethodTransformationReport`
  gains matching `growthPercent` and `appliedBudget` properties (additive, defaulted). Version 2 is
  backward compatible — every version 1 field keeps its name and meaning. Documented in
  `docs/protection.md` (and `.ja.md`); covered by `TransformationReportDetailTest`, which also guards
  that the report (it carries original names) is a standalone file and never an entry in the output JAR.

## [1.0.0]

First release with a defined API stability contract — see
[docs/api-stability.md](docs/api-stability.md) ([日本語](docs/api-stability.ja.md)) for exactly
what is and isn't covered by semver going forward.

### Fixed

- `module-info.class`'s `exports`/`opens` directives and its concealed-package list are now
  rewritten to track relocation under `--flatten-packages`. Previously they stayed at their
  original package name even when every class in that package moved, leaving a descriptor that
  claimed the wrong location. `uses`/`provides`/the module's main class already followed renamed
  classes correctly before this fix, independent of flattening. `requires` directives and the
  module's own declared name are still never rewritten, by design.

### Added

- `scripts/verify-jpms-module.py`, run in CI: builds a real `module-info`-bearing fixture,
  transforms it with `--flatten-packages`, and confirms the descriptor is correct and the output
  runs both on the classpath and on the module path (`java -p out.jar -m <module>`).
- CLI `--stacktrace`: prints the full cause chain and stack trace on failure instead of just the
  one-line message. Off by default; consumed before parsing, like `--preset`/`--preset-dir`.
- `docs/api-stability.md`/`.ja.md`: the stability policy referenced above.
- README/README.ja.md: documented a measured `@Virtualize` call-overhead order of magnitude
  (~60x median latency in a local synthetic benchmark; see the "Method virtualization" section).

### Changed

- README/README.ja.md: added a Quickstart with five usage patterns (Gradle defaults, Gradle with
  a seed/strong protection, CLI defaults, CLI with common flags, targeting a platform); the Gradle
  plugin section now leads with the real published release repository instead of a local
  `includeBuild`.
- Removed the maintainer-only publish workflow (`secrets.properties`, signing keys, `./gradlew
  publish` usage) from the public README; that is documented nowhere now, since only the
  maintainer publishes.
- Fixed several long-dangling links to `docs/implementation-status.md`, which was never a tracked
  file (README.md/.ja.md, obfaryn-api's READMEs, obfaryn-runtime's README, AGENTS.md).

### Validation for this release

- Live Paper 1.21.8 run of a `--flatten-packages`/`strong`-protected plugin (BallGame): loads,
  enables, and disables cleanly.
- Local Maven publish, consumed from a separate throwaway Gradle project (plugin +
  `obfaryn-annotations` `compileOnly` + a `keep` rule) end to end.
- Remote CI (`Verification` workflow) green on `main`.
- A combined-feature correctness suite (sealed interfaces, records, pattern-matching switch,
  enums with abstract methods, default interface methods, lambdas/method references/closures,
  streams, varargs, try-with-resources, exception cause chains, reflection on methods and fields,
  deep non-tail recursion, and an 8-thread/160k-operation concurrent read/write/`synchronized`
  stress test) under every strong-protection feature simultaneously: byte-for-byte identical
  output to the unobfuscated baseline across 5 runs, zero rejected transformations.
- A deliberately tangled control-flow stress test (goto-style state machine, labeled
  break/continue across nested loops, switch fallthrough, try/finally interacting with
  continue/return, mutual recursion) under the same full protection: correct output. One
  unreproducible `Failed transforming with rename` failure was observed once; 23 immediate
  retries of the identical invocation all succeeded. Not a confirmed defect, but not fully
  explained either — `--stacktrace` (added this release) would help diagnose a recurrence.
- Execution under real JDK 8 and JDK 17 runtimes (not just targeted bytecode versions), including
  the embedded prelink-runtime path under JDK 8.
- Synthetic scale check: a 20,000-class application obfuscates correctly with `strong` protection
  in ~34s; enabling `--call-indirection` broadly across that many call sites adds tens of seconds
  of first-use `invokedynamic` linkage cost at startup (not reduced by `--prelink-calls`, which
  only moves when the cost is paid). Not yet mitigated or warned about automatically — worth
  being deliberate about `--call-indirection`'s scope on large applications.

## [0.2.0]

### Added

- `TransformationPackageProvider` is now the one ServiceLoader-discoverable extension point for
  everything that only needs `TransformerRegistry` (add/replace/disable passes) as well as
  anything that also needs `AssemblyContext`: ignore the `context` parameter when a recipe only
  needs the registry (see `examples/custom-extension`'s `ExamplePackageProvider`).
- `obfaryn list-extensions` (CLI) and the Gradle `listObfarynExtensions` task: list every
  discovered platform/transformation-package provider ID visible to the host, without reading an
  input JAR or running a transformation.
- Named presets: CLI `--preset NAME` expands to Picocli's own `@<dir>/NAME.args` syntax, resolved
  against `--preset-dir` (repeatable), then project-local `.obfaryn/presets/`, then user-global
  `~/.obfaryn/presets/`. `obfaryn list-presets` discovers what's available without applying one.
- `withExtensionClassLoader`/`ExtensionListing` (`obfaryn-core`): shared implementation behind the
  CLI and Gradle plugin's extension-classloader handling and provider listing, replacing four
  near-identical hand-rolled copies.

## [0.1.14] and earlier

See prior commit history; no changelog was kept before this file was added.
