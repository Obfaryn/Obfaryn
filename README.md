<p align="center"><img src="docs/assets/obfaryn-logo.png" alt="Obfaryn" width="600"></p>

# Obfaryn

<p align="center">
  <a href="https://central.sonatype.com/namespace/com.peco2282.obfaryn"><img src="https://img.shields.io/maven-central/v/com.peco2282.obfaryn/obfaryn-core?label=Maven%20Central&color=blue" alt="Maven Central"></a>
  <a href="https://github.com/Obfaryn/Obfaryn/actions/workflows/verification.yml"><img src="https://img.shields.io/github/actions/workflow/status/Obfaryn/Obfaryn/verification.yml?branch=main&label=build" alt="Build"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/Obfaryn/Obfaryn?color=brightgreen" alt="License: MPL-2.0"></a>
  <img src="https://img.shields.io/badge/Java-8%2B-ED8B00?logo=openjdk&logoColor=white" alt="Java 8+ (library & CLI bytecode)">
  <img src="https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.1 (language level)">
  <a href="https://obfaryn.github.io/Obfaryn/api/"><img src="https://img.shields.io/badge/API%20docs-Dokka-025997" alt="API docs"></a>
</p>

[日本語](README.ja.md) · [API docs](https://obfaryn.github.io/Obfaryn/api/)

An ASM-based obfuscator for Kotlin/JVM and Java JARs: string/number literal encryption, class/method/field renaming, optional control-flow and call-indirection protection, VM-style method virtualization, and offline integrity sealing. Releases are published to [Maven Central](https://central.sonatype.com/namespace/com.peco2282.obfaryn).

Choose the shortest path for what you want to do:

| Goal | Start here |
| --- | --- |
| Protect a JAR from Gradle | [Gradle quickstart](#gradle-plugin-defaults) |
| Protect a JAR from a terminal | [CLI quickstart](#cli-defaults) |
| Review requirements and module roles | [Requirements](#requirements) |
| Configure policies, budgets, or prelinking | [Protection controls](docs/protection.md) |
| Build an extension or custom recipe | [Assembly guide](docs/assembly.md) |
| Measure runtime or build-time cost | [Performance measurement](docs/performance.md) |
| Evaluate a new strength feature before shipping it | [Protection-strength evaluation](docs/strength-evaluation.md) |

> [!IMPORTANT]
> Obfuscation changes representation, not trust boundaries. Keep secrets and authorization decisions outside distributed client code. Start with the default profile, verify the transformed JAR, and enable expensive protections only for methods that need them.

## Quickstart

### Gradle plugin: defaults

`settings.gradle.kts`:
```kotlin
pluginManagement {
  repositories {
    gradlePluginPortal()
    mavenCentral()
  }
}
```

`build.gradle.kts`:
```kotlin
plugins {
  java
  id("com.peco2282.obfaryn") version "1.2.0" // replace with the latest published version
}
```

No `obfaryn { ... }` block is needed — `protection = "standard"`, `platform = "auto"`, string/number encryption, debug-info stripping and renaming are all on by default. Run:
```bash
./gradlew obfuscateJar
```
Output: `build/libs/<name>-obfuscated.jar`, with a `.mapping.txt` beside it. See [Gradle plugin](#gradle-plugin) for every option.

### Gradle plugin: reproducible strong protection

```kotlin
obfaryn {
  seed = 123L                              // reproducible output across runs
  protection = "strong"                    // adds control flow + stricter output checks
  applicationPackages = listOf("com.example.myapp") // required by strong protection
  keep = listOf("com.example.myapp.PublicApi")      // keep a public entry point's name
}
```

### CLI: defaults

Install from a GitHub Release (Linux/macOS):
```bash
curl -fsSL https://raw.githubusercontent.com/Obfaryn/Obfaryn/main/scripts/install.sh | bash
```
Windows (PowerShell):
```powershell
iwr https://raw.githubusercontent.com/Obfaryn/Obfaryn/main/scripts/install.ps1 -UseBasicParsing | iex
```
Or build from a checkout:
```bash
git clone https://github.com/Obfaryn/Obfaryn.git && cd Obfaryn
./gradlew :obfaryn-cli:installDist
./obfaryn-cli/build/install/obfaryn/bin/obfaryn input.jar
```
Then, from anywhere:
```bash
obfaryn input.jar
```
Same `standard` defaults as the Gradle plugin. Output: `input-obfuscated.jar` beside the input. See [CLI](#cli) for every flag.

### CLI: common options

```bash
obfaryn input.jar -o output.jar --seed 123 --protection strong \
  --application-package com.example.myapp --keep com.example.myapp.PublicApi
```

Save a flag combination you reuse across projects as a named preset — see [Named presets](#named-presets).

### Platform integration: Paper or Spring Boot

```kotlin
dependencies {
  obfarynPlatform("com.peco2282.obfaryn:obfaryn-platform-paper:1.2.0")
  // or: obfarynPlatform("com.peco2282.obfaryn:obfaryn-platform-springboot:1.2.0")
}
obfaryn {
  platform = "paper" // or "springboot"
}
```
`obfarynPlatform` resolves from the same release repository as the plugin itself; it is not added to the application's own classpath or the output JAR. CLI equivalent: download the platform's JAR yourself and pass it with `--extension`, e.g. `obfaryn input.jar --extension obfaryn-platform-paper-1.2.0.jar --platform paper`. See [Discover an extension JAR](docs/assembly.md#discover-an-extension-jar).

`obfaryn-platform-paper` detects a plugin from a `plugin.yml` or `paper-plugin.yml` descriptor, keeps those resources and the entrypoint class names (`main`, `bootstrapper`, `loader`) they reference, and keeps event handlers (`@EventHandler`), scheduler callbacks (`BukkitRunnable`/`Runnable.run`) and plugin lifecycle methods (`onLoad`/`onEnable`/`onDisable`), plus whatever they call, as plain bytecode rather than virtualizing them. It also preserves Bukkit's reflective `ConfigurationSerializable` contract: for a serializable type in the plugin's own packages it keeps the `public static deserialize(Map)` / `valueOf(Map)` method name Bukkit looks up by reflection, and — unless the type carries an explicit `@SerializableAs` alias — keeps its class name, since an un-aliased type is stored in YAML under its own name. Field and other member names stay renameable. Set the platform option `keep-configuration-serializable=false` (e.g. `--platform-option keep-configuration-serializable=false`, or `platformOptions = mapOf("keep-configuration-serializable" to "false")`) to opt out. It likewise keeps the `public static getHandlerList()` accessor of a custom `Event` subclass, which Bukkit invokes by reflection when registering the event; opt out with `keep-event-handler-list=false`.

`obfaryn-platform-springboot` detects a Spring Boot application from an `@SpringBootApplication` class or a `META-INF/MANIFEST.MF` `Start-Class` attribute alone — it does not require the Spring Boot/Framework jars on the classpath, and does not unpack a Spring Boot executable jar's nested `BOOT-INF/classes`/`BOOT-INF/lib` layout; point it at a plain (non-fat) jar and package the result afterwards. An archive with that nested layout, or a WAR, is rejected with an error. It protects `@Scheduled`/`@EventListener`/`@Async` methods and the application's `main` method, plus whatever they call, from virtualization the same way `obfaryn-platform-paper` protects event handlers and tick callbacks.
Types annotated with `@ConfigurationProperties` retain their class name and public member names so
external property keys continue to bind; private implementation members remain renameable. For an
annotated factory method, its method name and the application return type's public contract are kept.
`@Bean` factory methods in the application's own classes keep their names, since a `@Bean` method's
name is the default id of the bean it produces and name-based lookup (`@Qualifier`, `getBean(String)`,
`@DependsOn`, SpEL `@beanName`) depends on it; opt out with the platform option
`keep-bean-method-names=false`.

`obfaryn-platform-mc-mod` adds three Minecraft mod-loader providers — `fabric`, `forge` and
`neoforge` — detected from a loader descriptor (`fabric.mod.json`, `META-INF/mods.toml`,
`META-INF/neoforge.mods.toml`) or the loader's own marker (a Fabric initializer interface, a Forge
or NeoForge `@Mod` class) without the loader jars on the classpath. Each keeps its mod/entrypoint
class names and loader resources verbatim; Forge and NeoForge additionally keep `@SubscribeEvent`
handlers and whatever they call as plain bytecode, the same hot-path policy the Paper and Spring Boot
providers apply (Fabric registers callbacks as lambdas, so it declares no annotation-driven
exclusions). Contributors can verify provider loading, policy application and output execution with
`python3 scripts/verify-mc-mod-extension.py` after building the CLI distribution and
`:platforms:mc-mod:jar`.

The published Paper, Spring Boot and Minecraft mod platform JARs include the small `obfaryn-platform-kit`
implementation they need, so a CLI user passes only the selected platform JAR to `--extension`.
Repository contributors can verify Spring Boot provider loading, policy application, transformation,
and output execution with `python3 scripts/verify-springboot-extension.py` after building the CLI
distribution and platform JAR. The script uses compatible annotation stubs to stay offline; it does
not start the Spring Framework or claim application-level Spring compatibility.
The separate, networked `python3 scripts/verify-springboot-runtime.py` check builds a pinned real
Spring Boot application and runs both the original and strongly transformed plain JAR. It covers
component scanning, constructor injection, configuration-property binding, scheduling, event listeners, async proxies, and clean
context shutdown while keeping the original application JAR off the transformed runtime classpath.

---

Build your own parts and recipes with API-only dependencies; core has no standard transformation dependency. See [assembly and extension contracts](docs/assembly.md).

Percentage growth budgets include a default cumulative allowance of 64 added instructions so small Kotlin lambdas can still receive string encryption. Configure it with Gradle `performance { growthAllowanceInstructions = 64 }` or CLI `--growth-allowance-instructions 64`; use `0` for a strict ratio. Added-instruction and output-code limits still apply. See [structural budgets](docs/protection.md#structural-budgets) for the formula and precedence.

Feature-by-feature annotations, cumulative structural budgets, integer expressions, bounded prelinking and repeatable public-project/performance checks are documented in [Protection controls](docs/protection.md).

Generated helper classes from budgeted body passes participate in code-size budgets and per-method reporting. Output-path checks also reject hard-link and symbolic-link aliases of inputs and other artifacts.

Gradle supports `controlFlow { mode = "light" }`, `calls { enabled = true; prelink = true }`,
`arithmetic { enabled = true; maxOperationsPerMethod = 4 }`, `reports { methods = "build/methods.json" }`
and `rules { method("com/example/.*") { calls = false } }`. CLI counterparts include
`--control-flow-mode light` and `--disable-feature 'calls=com/example/.*'`.
See [configuration examples and precedence](docs/protection.md#gradle-and-cli-configuration).

## Requirements

The build uses JDK 21 and Kotlin Gradle Plugin 2.4.21. The `obfaryn-api`, `obfaryn-annotations`, `obfaryn-core`, `obfaryn-standard`, `obfaryn-transformer`, and CLI modules use Kotlin language/API version 2.1 and Java 8 bytecode. The optional `obfaryn-runtime` module is Java-only, targets Java 8 and has no external dependencies. The Gradle plugin requires Java 17 or later. The Java version needed by an obfuscated JAR also depends on the input and enabled transformations.

| Module | Purpose |
| --- | --- |
| `obfaryn-api` | Platform and transformer interfaces |
| `obfaryn-annotations` | Source-level transformation policies |
| `obfaryn-runtime` | Optional Java 8 prelink API and zero-dependency runtime templates |
| `obfaryn-standard` | Standard recipe, renaming, VM, integrity and configured facade |
| `obfaryn-core` | Standard-free archive engine, assembly, budgets and verification |
| `obfaryn-transformer` | Standard transformers (strings, numbers, control flow, metadata) |
| `obfaryn-bytecode` | Standard-free ASM helpers (instruction builder and DSL, descriptor/annotation/subtype helpers) for generating and editing method bytecode when writing obfuscation extensions — authoring helpers, not a general bytecode-analysis library |
| `obfaryn-cli` | Command-line application |
| `obfaryn-gradle-plugin` | Gradle integration |
| `obfaryn-platform-kit` | Kotlin helpers (annotation/subtype/call-graph checks) for writing a `Platform`, hiding raw ASM |
| `platforms/paper` | External Paper platform provider (`obfaryn-platform-paper`) |
| `platforms/springboot` | External Spring Boot platform provider (`obfaryn-platform-springboot`) |
| `platforms/mc-mod` | External Minecraft mod platform providers (`obfaryn-platform-mc-mod`: `fabric`/`forge`/`neoforge`) |
| `obfaryn-benchmarks` | JMH micro-benchmarks for per-call transformation-pass overhead; see [docs/performance.md](docs/performance.md) |

## License

Obfaryn's original source code, including its API, annotations, core, CLI, and Gradle plugin, is licensed under the [Mozilla Public License 2.0](LICENSE). If you modify and distribute an Obfaryn source file, make that file's source available under MPL 2.0. Separate files that merely use Obfaryn can have their own license. The Gradle Wrapper and third-party dependencies retain their respective licenses.

Because Obfaryn embeds and generates runtime code (the `obfaryn-runtime` templates and the verifier, virtualization, prelink/linkage, call-indirection, and literal-decoder code) into the JARs it produces, the [Obfaryn Output and Runtime Exception](LICENSE-EXCEPTION) grants additional permission: you may ship that embedded code inside your obfuscated output under terms of your own choosing (including proprietary), without the output or your own code becoming MPL-covered. The exception adds permission only for code embedded in outputs; distributing Obfaryn itself stays under the MPL.

## CLI

On Windows, build and run the application distribution:

```powershell
.\gradlew.bat :obfaryn-cli:installDist
.\obfaryn-cli\build\install\obfaryn\bin\obfaryn.bat input.jar -o output.jar --platform paper --seed 123 --keep com.example.PublicApi
```

On other platforms, use `./gradlew` and the generated `bin/obfaryn` script. `--platform` accepts `auto` (default), `generic`, and IDs supplied by installed platform providers such as `paper`, `springboot`, `fabric`, `forge` or `neoforge`. The Paper example requires `obfaryn-platform-paper` on the runtime classpath.

With the installed distribution's `bin` directory on `PATH`:

```shell
obfaryn input.jar                         # Defaults to input-obfuscated.jar beside the input
obfaryn --seed=42 input.jar --keep-debug-info
obfaryn obfuscate input.jar -o output.jar  # Explicit command is optional
obfaryn @obfaryn.args
obfaryn --help
```

Options can appear before or after the input, and accept `--option=value`. Reuse long configurations with argument files. For example, `obfaryn.args`:

```text
input.jar
--output "build/protected jars/output.jar"
--seed 42
--keep 'com.example.api.**'
--keep-debug-info
```

Quote values containing spaces or `#`. `--keep-debug-info` preserves source/debug data. `--no-string-constant-fields` and `--no-number-constant-fields` disable field extraction independently without disabling method literal transformations.

### Named presets

An `obfaryn.args` file works, but needs its full path on every invocation and has no name to discover or share. `--preset NAME` is the named counterpart: it expands to `@<dir>/NAME.args`, resolved against (highest priority first) `--preset-dir DIR` (repeatable), then the project-local `.obfaryn/presets/`, then the user-global `~/.obfaryn/presets/`. The user-global directory covers the case of an individual's own reusable recipe library: save a recipe there once and reuse it with `--preset NAME` from any project, no path typing. `--preset`/`--preset-dir` are not ordinary options — they are substituted into `@file` syntax before Picocli parses anything, so a preset file uses exactly the `obfaryn.args` format above, and may itself contain further `@file`/`--preset` entries.

```shell
mkdir -p ~/.obfaryn/presets
cat > ~/.obfaryn/presets/strong-paper.args <<'EOF'
--platform paper
--protection strong
--control-flow-mode light
EOF
obfaryn input.jar --preset strong-paper -o output.jar
obfaryn list-presets          # Discover what's available, without applying anything
obfaryn list-presets --show   # ... and print each recipe's argument lines inline
obfaryn save-preset mine --from-profile aggressive   # Seed an editable preset from a built-in profile
```

A preset name may contain letters, digits, `-`, `_` and `.`, not path separators; an unresolved name fails before any other argument is parsed. `list-presets` accepts the same `--preset-dir`, but — unlike `--preset` on every other command — parses it as an ordinary option to control what it scans, rather than consuming it to resolve a preset; its `--show` flag also prints each preset's argument lines so you can read a recipe without opening the file. `save-preset NAME --from-profile PROFILE` writes a built-in profile's options to `<dir>/NAME.args` (project-local `.obfaryn/presets` by default, or `--preset-dir`), which bridges profiles and presets: start from a built-in bundle, then edit the file and apply it with `--preset NAME`. It refuses to overwrite an existing preset unless `--force` is given.

### Profiles: built-in default bundles

`--profile NAME` applies one of the built-in bundles of recommended defaults — `minimal`, `balanced` or `aggressive` — as a baseline, so a one-flag invocation reaches a sensible configuration without listing a dozen options. These are the **same bundles** as the Gradle plugin's `profile = "..."` (defined once and shared), so a project configures the same thing from either surface.

Like `--preset`, `--profile` is consumed before parsing and is a baseline, not a lock: any explicit option **after** it wins, so pick a profile and then override individual knobs.

```bash
obfaryn input.jar --profile balanced -o output.jar
obfaryn input.jar --profile aggressive --control-flow-mode none   # baseline, then override one knob
obfaryn list-profiles   # Show each built-in profile and the settings it applies
```

`--profile` selects built-in bundles only; compose your own reusable bundle with `--preset` (above). A CLI knob with only a `--no-*` form cannot be re-enabled after a profile disables it — pick a different profile or set the individual options that exist.

### Shell completion

`scripts/install.sh` installs a bash completion script automatically (to `${XDG_DATA_HOME:-~/.local/share}/bash-completion/completions/obfaryn`; needs the `bash-completion` package to be auto-sourced). PowerShell has no completion script — picocli's `AutoComplete` only emits bash/zsh. To generate one yourself, or for Zsh:

Generate and source the completion script in your shell to complete commands, options, choices, and file paths:

```bash
obfaryn completion bash > obfaryn-completion.bash
source ./obfaryn-completion.bash
```

For Zsh (the generated script initializes `compinit` / `bashcompinit`):

```zsh
obfaryn completion zsh > obfaryn-completion.zsh
source ./obfaryn-completion.zsh
```

Keep the generated file and source it from `.bashrc` / `.zshrc` for subsequent sessions. Regenerate it after CLI upgrades.

| Option | Effect |
| --- | --- |
| `--mapping path` | Set the mapping path. By default, renaming creates `*.mapping.txt` beside the output JAR. |
| `--report path` | Write transformation counts and warnings as JSON. |
| `--dry-run` | Show planned counts and mapping without writing a JAR or mapping. |
| `--verify-output` | Validate written classes with ASM `CheckClassAdapter` and, when frames are recomputed, check reference types as the JVM verifier would. A failure distinguishes a type missing from `--classpath` (an environmental gap, pointing you to the dependency) from genuinely invalid bytecode, naming the class and any active non-standard passes. |
| `--experimental-reflection-scan` | Opt-in heuristic: also warn when a `Class.forName`/`ClassLoader.loadClass` name is built dynamically but carries a constant application-package prefix. Off by default; keeps nothing automatically — add an explicit `--keep` or exclusion for the affected classes. |
| `--classpath dependency.jar` | Add an external dependency; repeat as needed. |
| `--apply-mapping file` | Re-apply a separately-obfuscated artifact's mapping so references to it match its shipped names; repeat as needed. That artifact must also be on `--classpath`. See [Re-applying a shipped artifact's mapping](#re-applying-a-shipped-artifacts-mapping). |
| `--recompute-frames` | Recalculate StackMap frames. |
| `--application-package package` | Add an application package root; repeat as needed. |
| `--strip-generic-signatures`, `--keep-method-parameters` | Control signature and parameter metadata. |
| `--strip-parameter-names` | Blank the names baked into Kotlin `Intrinsics` null checks, casts to non-null types and lateinit access errors. Opt-in; changes those exception messages, so keep classes that reflect on them. |
| `--keep-obfuscation-annotations` | Keep Obfaryn's own build-time policy annotations in the output. They are stripped by default: runtime-invisible, but they reveal in plaintext which methods were protected. |
| `--keep-annotation ANNOTATION`, `--strip-annotation ANNOTATION` | Keep or additionally strip a specific annotation type (fully-qualified name or descriptor) from the output; repeatable. Keep overrides every strip source; an annotation in both is rejected. |
| `--no-string-encryption`, `--no-number-obfuscation`, `--no-rename` | Disable individual passes. |
| `--externalize-strings`, `--externalize-numbers` | Store encrypted string payloads / selected numeric values in one archive resource (`META-INF/obfaryn/c0`) read at run time by an injected Java 8 reader, instead of inline constant-pool entries. Require string encryption / numeric obfuscation respectively; off by default. The value leaves the class's constant pool, defeating plain constant scanning of the class, but is not a cryptographic or anti-dump guarantee. Gradle: `string { externalize = true }` / `number { externalize = true }`. |
| `--floating-point-constant-fields` | Hoist each selected `float`/`double` literal into a synthesized `static final` field read via `GETSTATIC`, obfuscating its value once in `<clinit>` instead of inline on every call — keeps a hot, non-virtualizable method's body literal-free at near-zero steady-state cost. `float`/`double` only, and only where `--externalize-numbers` does not store the value; requires numeric obfuscation; off by default. Gradle: `number { floatingPointFields = true }`. |
| `--require-virtualized REGEX` | Fail the build unless a selected, eligible method matches this regex (over the original `owner.method(descriptor)` identity); a guardrail against a core method silently dropping out of virtualization. Repeatable. Gradle: `virtualize { requireMethods = listOf("...") }`. |
| `--virtualize-follow-lambdas` | Also virtualize the synthetic bodies of lambdas/SAM conversions created inside a selected method (owner analysis over original identities: the `LambdaMetafactory` handle and `EnclosingMethod` synthetic classes), so inline-in-a-lambda logic is sealed without hand-extracting it. Opt a single lambda out with an `Obfaryn.noVirtualize()` call in its body; `@HotPath`/`@NoVirtualize` on the enclosing method propagate. Requires virtualization; off by default. Gradle: `virtualization { followLambdas = true }`. |
| `--virtualize-decoders` | Virtualize the injected runtime decoder itself, so the plain decode routine is no longer in the shipped bytecode (a tool that lifts the shipped decoder meets a virtual program). With the built-in open-source codec this alone does not defeat static recovery — the algorithm is public and the per-site key stays at the call sites; its value is realized with a non-public codec and key/tweak hiding. v1 covers the per-class string decryptor; its per-site cache keeps interpreter overhead to the first access of each string site. Requires string encryption; off by default. Gradle: `virtualization { decoders = true }`. |
| `--diversify-string-codecs` | Draw one string-encryption codec per class from the bundled set (the configured strategy plus the other built-in codecs) instead of one codec for the whole archive, so a static attack that reimplements one decoder no longer covers every class. Baseline diversity only: it does not remove the per-class decoder oracle (an attacker who runs the shipped decoder is unaffected). Requires string encryption; off by default, where output stays byte-identical to the single-codec path. Gradle: `string { diversifyCodecs = true }`. |
| `--stacktrace` | Print the full cause chain and stack trace on failure, instead of just the one-line error. Consumed before parsing, like `--preset`; not an ordinary option. |

`--keep` accepts an exact class, `com.example.*` for one package, `com.example.api.**` recursively, `com.example.Class#method()V` for a method, and `com.example.Class#field` for a field. Method signatures use JVM descriptors. `@KeepName` preserves only a declaration's name.

A class that declares a `native` method is kept automatically, with no `--keep` rule: its class name, its field names, its `native` method names, and its static/non-overridable method names are all preserved, so a hand-written JNI library keeps working with the default `Java_<package>_<Class>_<method>` link symbols and with `GetFieldID`-by-name lookups from native code. The one boundary: an *overridable* instance method on such a class is still renamed in lock-step with its inheritance family — required so an override stays name-aligned with the supertype method it implements (otherwise an `AbstractMethodError`) — so if native code resolves one by name through `GetMethodID`, keep it explicitly with `--keep`/`@KeepName`.

To translate a stack trace using a saved mapping:

```shell
obfaryn deobfuscate-stacktrace --mapping output.mapping.txt stacktrace.txt
```

Frames (`at app//a.b.c(...)`, with an optional class-loader or module prefix) and exception headers (`Exception in thread "main" a.b`, `Caused by: a.b`, `Suppressed: a.b`) are rewritten to the original class names, and a method name is restored when its obfuscated name maps to exactly one original name. Omit the file (or pass `-`) to read the trace from standard input, e.g. `... | obfaryn deobfuscate-stacktrace --mapping output.mapping.txt`. Class names inside a free-text exception message are not rewritten, an overloaded or colliding method name that a frame cannot disambiguate stays as is, and removed line numbers and source file names cannot be restored.

### Diagnostics

Two read-only subcommands turn a build's artifacts into actionable answers without re-running obfuscation.

`diagnose` joins a build's mapping and `--transformation-report` to explain, for one original or obfuscated class/method, which reporting passes touched it, how (`applied` / `rejected` / `skipped`) and why — so a name recovered from a crash in a shipped JAR becomes "which setting to narrow and re-verify" instead of broadly disabling protections. It then prints, per finding, the provenance of that decision (an `applied` pass is a suspect for a post-obfuscation fault; a budget-`rejected` pass rolled the method back to its original bytecode and so is not the cause) and the exact lever to change it: the pass's own `--disable-feature`/`--exclude-virtualization` option scoped to the class as an anchored regex, `--control-flow-mode none`, the relevant budget lever, or removing the annotation/feature-policy that skipped it. `--jar` checks the mapping's provenance against the output so a mismatched build is caught; `--json` emits machine output including a `suggestions` array.

```shell
obfaryn diagnose --transformation-report report.json --mapping output.mapping.txt --jar output.jar com.example.App#handle
```

`diagnose-set` is the N-artifact form: give it several artifacts' reports (and mappings) and one class/method, and it lines up how each artifact treated that member — `applied` / `rejected` / `skipped` / `absent` — marking a pass `DIVERGENT` when the artifacts that contain the member do not all give it the same status. A member hardened in one jar of a release but silently not in another is the per-artifact counterpart of `residual-leak-scan --release-set`'s uniform-vs-partial split. `--fail-on-divergence` exits non-zero for CI; `--json` emits the per-artifact cells.

```shell
obfaryn diagnose-set --artifact api.report.json=api.mapping.txt --artifact app.report.json=app.mapping.txt com.example.Shared#check
```

`abi-diff` compares the public/protected surface of a previous output JAR and the current one, reporting members a consumer compiled against the previous JAR would no longer resolve — a rename, a dropped or hidden member, or a changed JVM descriptor — as breaking, and additions as compatible. It exits non-zero on any break for CI gating; `--json` emits machine output.

```shell
obfaryn abi-diff --old previous-obfuscated.jar current-obfuscated.jar
```

`consistency-check` audits several already-built artifacts (each an output JAR plus its `.mapping.txt`) against one another, without rebuilding, to catch renames that disagree across a release set: a mapping applied to a dependency that was later rebuilt, a diamond dependency whose two paths were built against different versions, a swapped JAR/mapping pair, or a cross-artifact reference that would fail to link at runtime. It runs three checks — provenance digests, same-identity-same-name across mappings, and cross-artifact reference resolution — and exits non-zero on any mismatch for CI gating; `--json` emits machine output. It reads original names from the mappings, so keep its inputs out of distributed artifacts. A whole-program assembly (one mapping, several output JARs) is audited by listing each JAR paired with that one mapping.

```shell
obfaryn consistency-check --artifact api-obfuscated.jar=api.mapping.txt --artifact app-obfuscated.jar=app.mapping.txt
```

### Cross-artifact assembly (experimental)

When an internal API library, its implementation, and the application that uses it are separate JARs, obfuscating them one at a time breaks the links between them: renaming an API symbol leaves the consumers pointing at the old name. The `assemble` subcommand obfuscates several JARs in **one naming universe**, so an API symbol and every implementation and consumer reference to it follow the same rename and keep linking. It writes one output JAR per input and a single combined mapping. This is for a whole program that is built together; it is not the model where an obfuscated API is shipped and rebuilt later.

```shell
obfaryn assemble \
  -a api=api.jar \
  -a impl=impl.jar \
  -a app=app.jar=build/app-obf.jar \
  --artifact-args app=app.args \
  --seed 7 \
  --mapping build/assembly.mapping.txt
```

Each `--artifact`/`-a` is `ID=INPUT[=OUTPUT]` (repeatable); the output defaults to `INPUT-obfuscated.jar` beside the input. Renaming is decided once for the whole program through the session options (`--no-rename[-classes|-methods|-fields]`, `--flatten-packages`, `--target-package`, `--application-package`, `--seed`). Each artifact still selects its **own** platform and body passes through `--artifact-args ID=FILE`, an args file using the exact options of `obfuscate` (its renaming options are ignored, since rename is global). Sibling artifacts form the naming universe and are excluded from `--classpath` automatically; list only external dependencies there, and provider JARs with `--extension`. The single mapping defaults to `assembly.mapping.txt` beside the first output.

Two artifacts that define the same internal class name are rejected (one naming universe allows no duplicates). Per-artifact `--call-indirection`/`--prelink-calls` and integrity sealing run after the global rename; each sealed JAR verifies only itself. `--dry-run` in an args file is rejected. Artifacts that share a body `--seed` get distinct helper names. If several artifacts are named modules and end up containing the same (generated helper) package, a warning says they can only be loaded together on the class path. Output JARs are staged next to their destinations and published together only after every artifact is written and verified; a failure (including in an output processor) restores the previous files. This is best-effort, not a filesystem lock or crash-proof transaction.

### Re-applying a shipped artifact's mapping

Cross-artifact assembly needs every JAR at once. When instead an obfuscated artifact (typically an internal API) is **shipped first** and a consumer is obfuscated **later, in a separate build**, re-apply the first artifact's mapping so the consumer's references match the names it was actually shipped with:

```shell
obfaryn app.jar --output app-obf.jar \
  --application-package app \
  --apply-mapping api.mapping.txt --classpath api-obf.jar
```

`--apply-mapping` injects the API's renames as fixed assignments before the consumer allocates names, so references to the API resolve to its shipped names and the consumer's own names avoid them. Pass the shipped API JAR on `--classpath`. Repeat `--apply-mapping` for several upstream artifacts. The consumer's mapping is self-contained (it merges in the applied renames) and records each artifact's SHA-256 as provenance, so the whole chain stays verifiable.

Guards: a class present in both an applied mapping and the consumer input is rejected; two applied mappings that disagree on a name are rejected (identical entries merge, so a shared upstream reaching through more than one file is fine); and an applied mapping whose artifact on the classpath differs from the build it was made against is rejected as stale. The Gradle equivalent is `appliedMappings`.

### Compatibility rules

Kotlin metadata mode defaults to `AUTO`. Both `AUTO` and `PRESERVE` (`--preserve-kotlin-metadata`) retain application metadata and safely rewrite class names, types, JVM signatures, and Kotlin module maps during renaming or relocation; Eligible Kotlin functions, properties, and JVM member signatures are renamed together. Keep rules and external API overrides still apply. Names used by compiler conventions (including multifile facades, value-class ABI helpers, `@JvmStatic`, data-class components, and callable references) remain conservatively protected. Eligible default-argument methods and their `$default` helpers are renamed together, preserving Kotlin default calls and reflection. These protections are scoped to declaring classes and signatures; unrelated methods sharing a name are not kept. Enum constant names are retained. Entrypoints reported by the selected platform provider, or manifest entrypoints, establish application package roots; bundled classes outside known roots keep their names. Add roots with `--application-package`. Only explicit `STRIP` (`--strip-kotlin-metadata`) requests metadata removal throughout the JAR, subject to exclusions and annotation policies. Stripping may break Kotlin reflection or `kotlinx.serialization`; test in the target runtime.

Metadata compatibility follows `kotlin-metadata-jvm` 2.4.21 `readStrict`: readable metadata formats from 1.1 onward are supported, and formats older than 1.4 are upgraded to 1.4 when written. Unknown formats and opaque plugin payloads are explicitly rejected before output rather than rewritten unsafely. This is metadata-format compatibility, not a claim that every Kotlin compiler version has been tested.

Virtual methods are renamed together with their override family inside the JAR. Families overriding an external API (such as `Runnable.run`) or depending on an unresolved external superclass are kept. Supply dependencies with `--classpath` to improve hierarchy and access analysis. If frame recomputation requires an unresolved external type, Obfaryn fails instead of guessing frames; otherwise existing frames are retained.

Record class names can be renamed and relocated, including Kotlin nested records, without pinning their enclosing classes. Record component names, fields, accessors, and other record members remain protected together so reflection, canonical constructors, and generated object methods stay consistent. Explicit keeps, serialization identity, and native-method restrictions still apply.

Kotlin value classes can rename ordinary functions, properties, and backing fields alongside their class names. Boxing, unboxing, construction, and generated equality/hash/string ABI helpers retain their required names. JVM names used by Kotlin callers are pinned with coordinated `@JvmName` annotations and metadata, preventing consumers from recomputing incompatible mangled names after relocation. Existing `@JvmName` payloads and the underlying-property metadata are updated too. Kotlin consumer compatibility requires retained metadata.

Enum class names follow normal keep rules, while enum constant names are retained for `name()` and `valueOf()`. Annotation type names may change, but annotation element names are retained. Keep any declaration addressed by external code or configuration.

Eligible `static final` and Kotlin `const val` string and numeric fields inside application packages are moved from `ConstantValue` attributes into class initialization so literal passes can transform them. Explicitly kept fields are excluded. These fields cease to be Java compile-time constants, so keep constants that form an external API. Classes with a superclass other than `Object`, or with any implemented/extended interfaces, retain `ConstantValue`: supertype initialization may reenter the class before its `<clinit>`. The constant-field report counts these as `initializationSkippedClasses`; method literals are still transformed. String decoding also works during such reentry before its cache is initialized. See [semantic regression testing](docs/semantic-validation.md) for the differential test scope.

## Gradle plugin

The plugin ID is `com.peco2282.obfaryn`, published to [Maven Central](https://central.sonatype.com/namespace/com.peco2282.obfaryn). Add `gradlePluginPortal()` and `mavenCentral()` to `pluginManagement.repositories` in the consuming project's `settings.gradle.kts`:

```kotlin
pluginManagement {
  repositories {
    gradlePluginPortal()
    mavenCentral()
  }
}
```

To work against an unreleased local checkout of Obfaryn itself instead, use a composite build in place of the repository above:

```kotlin
pluginManagement { includeBuild("../Obfaryn") }
```

Configure the consuming project's `build.gradle.kts` (see [Quickstart](#quickstart) for the minimal, no-`obfaryn{}`-block case):

Platform providers and their runtime dependencies are loaded from `obfarynPlatform` during obfuscation. They are not added to application classpaths or the output JAR. Match the Obfaryn plugin version. Groovy DSL: `obfarynPlatform "com.peco2282.obfaryn:obfaryn-platform-paper:VERSION"`.

```kotlin
plugins {
  java
  id("com.peco2282.obfaryn") version "1.2.0" // replace with the latest published version
}

repositories {
  mavenCentral()
}

dependencies {
  obfarynPlatform("com.peco2282.obfaryn:obfaryn-platform-paper:1.2.0")
  compileOnly("com.peco2282.obfaryn:obfaryn-annotations:1.2.0")
}

obfaryn {
  platform = "paper"
  seed = 123L
  recomputeFrames = true
  string {
    enabled = true
    includeConstantFields = true
    externalize = false // Store encrypted payloads in one archive resource instead of inline
    // strategy = RollingStringEncryptionCodec() // Paired encryption and decoder generation
  }
  number { enabled = true; includeConstantFields = true; externalize = false; floatingPointFields = false }
  metadata {
    stripDebugInfo = true
    kotlinMetadataMode = "auto" // auto, preserve, strip
    stripGenericSignatures = false
    stripMethodParameters = true
    stripParameterNames = false // blank Intrinsics null-check / lateinit names; on under the aggressive profile
  }
  output {
    verify = true            // in-process JVM bytecode verification (alias of verifyOutput)
    directory = "build/obfaryn"
    fileName = "app-obfuscated.jar"
    mapping = "build/mappings/app.txt"
  }
  applicationPackages = listOf("com.example.app")
  keep = listOf("com.example.api.*")
  rename {
    classes = true
    methods = true
    fields = true
  }
}
```

`obfuscateJar` uses `shadowJar` when available, otherwise `jar`. Without output settings it writes `build/libs/*-obfuscated.jar` with a mapping. The plugin automatically supplies `runtimeClasspath` and `compileClasspath` for method renaming, frame recomputation, and annotation-selected virtualization.

To re-apply a separately-obfuscated dependency's mapping (the shipped-first-rebuild-later model, the counterpart of `obfuscateAssembly`), set `appliedMappings = listOf("api.mapping.txt")` (or `applyMapping { from("api.mapping.txt") }`, backed by the same list) and keep that obfuscated dependency on the classpath. References to it then match its shipped names; the same conflict, duplicate-class and stale-mapping guards apply. See [Re-applying a shipped artifact's mapping](#re-applying-a-shipped-artifacts-mapping).

**Recommended style:** configure features through the nested blocks — `string`, `number`, `metadata`, `rename`, `virtualize`, `controlFlow`, `calls`, `arithmetic`, `exclude`, `annotations`, `integrity`, `reports`, `output` — and keep the headline scalars (`profile`, `protection`, `seed`, `applicationPackages`, `keep`) at the top level. Every nested property is backed by the same value as its flat counterpart, which stays supported for backward compatibility; mix the two freely and the last assignment wins.

The nested `string` / `number` `enabled` flags and `metadata` properties share values with the existing flat properties (`stringEncryption`, `numberObfuscation`, `stripDebugInfo`, etc.); the last assignment wins. The same blocks work in Groovy DSL. `includeConstantFields = false` disables extraction only for that constant type. `string { externalize = true }` / `number { externalize = true }` (CLI `--externalize-strings` / `--externalize-numbers`) move the encrypted string payload / selected numeric value out of the class constant pool into one archive resource read at run time; they require string encryption / numeric obfuscation respectively, are off by default, and are byte-identical to the inline/arithmetic path when off. Both literal blocks accept an optional `random` generator; omitted generators follow the existing `seed`. To customize one, add `import java.util.Random` and set `random = Random(10)`. `string.strategy` accepts `StringEncryptionCodec`, pairing encryption with runtime decoder generation. Numeric customization uses `number.strategy` and `number.selector`. `number { floatingPointFields = true }` (CLI `--floating-point-constant-fields`) instead hoists each selected `float`/`double` literal into a synthesized `static final` field read with a single `GETSTATIC`, obfuscating its value once in `<clinit>` rather than inline on every call: it removes the plaintext literal from a hot, non-virtualizable method's body while keeping its steady state at one field read. It applies to `float`/`double` only and only where `externalize` does not already store the value, and is byte-identical to the inline path when off.

`output.directory` / `fileName` customize the output folder and name. An explicit `output.file = "dist/protected.jar"` takes precedence over both. `output.verify` and `output.reproducible` alias the flat `verifyOutput` / `reproducible` flags, so output behavior can be configured in the same block. An omitted `mapping` is placed beside the output JAR. Paths are project-relative or absolute. The default directory follows Gradle's `buildDirectory`, and the existing `outputSuffix` still applies to default names. Input, output, and mapping paths must differ. Because custom strategy and random-generator state cannot be reliably fingerprinted, `obfuscateJar` runs on every invocation.

### Smoke-testing the obfuscated JAR

The `smokeTestObfuscatedJar` task runs the obfuscated JAR in a forked JVM, so the real class loader verifies every class it loads and the configured entry point actually runs. This complements `verifyOutput` (in-process ASM bytecode verification at obfuscation time) by adding an end-to-end *execution* check on the artifact exactly as it ships — the JVM verifies application classes on load by default, and running the entry point exercises the reachable path, including runtime-generated code such as string decoders.

```kotlin
obfaryn {
  smokeTest {
    mainClass = "com.example.App"   // required; the task is skipped when unset
    args = listOf("--selftest")      // optional program arguments
    jvmArgs = listOf("-Xverify:all") // optional; forces verification of every loaded class
    additionalClasspath = listOf("test-fixtures.jar") // optional extra runtime entries
  }
}
```

```bash
./gradlew smokeTestObfuscatedJar
```

The task depends on `obfuscateJar` and runs its `mainClass` against the obfuscated JAR plus the project's resolved `runtimeClasspath` (external dependencies). The original project JAR is deliberately kept off that classpath so the run cannot silently fall back to the un-obfuscated classes; a non-zero exit fails the build. Name the entry point as it exists in the obfuscated JAR — keep your launcher class unrenamed (the usual case) or give its renamed name. Libraries with no entry point leave `mainClass` unset and the task is skipped; validate those with `verifyOutput` and consumer tests instead. Being a smoke test, it exercises only the reachable path, not every class, and does not establish live platform behavior.

### Profiles: recommended default bundles

`profile = "..."` applies a named bundle of recommended defaults so a project does not reinvent a full configuration. These are the same bundles the CLI exposes as `--profile NAME`, defined once and shared. Three platform-neutral profiles are built in:

- `minimal` — literal hiding only (string/number encryption), no renaming or structural change. Lowest risk and easiest to debug.
- `balanced` — renaming plus literal and integer-arithmetic obfuscation at the standard level, output verification on. No control flow or call indirection, so it stays broadly compatible.
- `aggressive` — strong protection with keyed switch dispatch, call indirection and integer arithmetic on top of renaming and literal obfuscation. Also turns on Kotlin metadata stripping and `stripParameterNames`, which remove readability evidence a decompiler reads for free. Highest analysis cost; more likely to stress a fragile input or to break Keep-dependent reflection and `kotlinx.serialization`, so verify the result in the real runtime.

A profile is a **baseline, not a lock**: it runs the moment `profile` is assigned and sets ordinary options, so anything set after it wins. Put `profile` first, then override specifics:

```kotlin
obfaryn {
  profile = "aggressive"   // baseline
  callIndirection = false  // override one knob from the profile
}
```

Register your own named bundle (for example from a convention or platform plugin) with `registerProfile("name") { ... }`, before the `profile = "name"` that uses it; a built-in name cannot be redefined. Platform-specific bundles are supplied this way by a platform provider rather than hard-coded here. Selecting a profile is optional; without one the defaults above apply. The same works in Groovy DSL.

Run `./gradlew obfarynProfiles` to list the available profiles, including any added with `registerProfile` — the Gradle counterpart of the CLI's `list-profiles`. In short, there are three distinct concepts: **profiles** are the shared built-in bundles, identical on the CLI (`--profile`) and in Gradle (`profile = "..."`); **presets** are the CLI's editable `.args` files (a CLI convenience — in Gradle you write the DSL instead); and **`registerProfile`** is the Gradle-only way to contribute a programmatic bundle. They are not duplicates of one another — each fits its surface.

A worked example — a bundle for a **public Paper plugin**, whose JAR is loaded by name by the server's `PluginClassLoader` and where verification and a cheap hot path matter more than maximum structural change:

```kotlin
obfaryn {
  // Register once, before `profile` is assigned — here directly, or from a convention plugin.
  registerProfile("paper-plugin") {
    profile = "balanced"       // rename + literal/arithmetic obfuscation, verifyOutput on
    platform = "paper"         // auto-keeps plugin.yml `main`, event HandlerLists and
                               // ConfigurationSerializable contracts (reflective, renamer-fragile)
    callIndirection = false    // no extra indirection on per-tick / per-packet paths
    controlFlowMode = "none"   // keep hot loops cheap; raise per method only where you measure a need
  }
  profile = "paper-plugin"
}
```

This captures the choices a public Paper plugin otherwise keeps re-deriving — renaming on with the platform's reflective-contract keeps, output verification on, and the hot-path-sensitive knobs left conservative — as one selectable baseline. Override any single knob after the `profile` line, as above.

### Cross-artifact assembly (experimental)

For a multi-module build where an internal API, its implementation, and the application are separate subprojects, obfuscating each JAR on its own breaks the references between them. The `obfarynAssembly` block obfuscates several subproject JARs in **one naming universe**, so a renamed API symbol stays consistent across every artifact. Apply the plugin on the aggregating project (usually the root) and list the participating subprojects; each subproject keeps configuring its **own** body passes through its own `obfaryn { }` block, while renaming is decided once for the whole program here.

```kotlin
// root build.gradle.kts
plugins { id("com.peco2282.obfaryn") version "1.2.0" }

obfarynAssembly {
  artifact(project(":api"))
  artifact(project(":impl"))
  artifact(project(":app"))
  rename { classes = true; methods = true; fields = true }
  seed = 7L                     // rename (session) seed; body seeds stay per subproject
  // flattenPackages = true; targetPackage = "shaded"
  // outputDirectory = "build/obf"  // default: each subproject's build/libs
}
```

The `obfuscateAssembly` task depends on each listed subproject's `jar` (or `shadowJar`), collects their settings and JARs into one session, and writes one obfuscated JAR per subproject plus a single mapping (default `build/obfaryn/assembly.mapping.txt`). Sibling artifacts form the naming universe and are excluded from the dependency classpath automatically. The task is registered on every project the plugin is applied to but only runs where `artifact(...)` is declared. Duplicate class names across artifacts are rejected; per-artifact `callIndirection`/`prelinkCalls`, integrity sealing, `transformationPackage(...)` and `pipeline { }` apply as in `obfuscateJar`, except that a custom renaming pass is not run (a warning says so) and `dryRun` is rejected; output JARs are staged and published together, with previous files restored on failure (best-effort, no locking). Groovy DSL uses the same block. The existing single-artifact `obfuscateJar` task is unchanged.

## Core and platform API

`Obfuscator(ObfuscationConfig(...)).obfuscate(input, output)` is the core entry point:

```kotlin
val config = ObfuscationConfig(
  platform = "paper",
  platformConfiguration = {
    keepClass("com.example.PublicApi")
    keepMethod("com.example.Plugin", "publicEntry", "()V")
    keepResource("config.yml")
  },
)
Obfuscator(config).obfuscate(input, output)
```

The platform SPI is framework-neutral: Paper, Velocity, private runtimes, and project-specific conventions all implement the same `Platform` interface. A `PlatformProvider` supplies metadata and creates a fresh platform for each run. Register it in `META-INF/services/com.peco2282.obfaryn.api.PlatformProvider`. `detect` returns a confidence score and reasons, while `configure` contributes keep, resource, reflection, and virtualization-performance policies. `entrypoints` reports externally invoked lifecycle classes. IDs must be unique and nonempty; `auto` is reserved, and provider API versions must match `PlatformApi.VERSION`.

Paper support lives outside core in `platforms/paper` and is published as `com.peco2282.obfaryn:obfaryn-platform-paper`. Core treats `plugin.yml` as an ordinary resource unless that provider is present.

Platform discovery locations are deliberately not part of the SPI. A future loader may receive any number of JAR files or directories from the CLI; implementations must not assume a directory named `platforms`. Platform-specific frontend settings use `PlatformOptions`, supplied by CLI as repeatable `--platform-option key=value` arguments or by Gradle through `platformOptions`.

```kotlin
class CustomPlatformProvider : PlatformProvider {
  override val metadata: PlatformMetadata = DefaultPlatformMetadata(
    id = "custom",
    displayName = "Custom Runtime",
    implementationVersion = "1.0.0",
  )

  override fun create(): Platform = CustomPlatform(metadata)
}

class CustomPlatform(
  override val metadata: PlatformMetadata,
) : Platform {
  override fun detect(context: PlatformContext): PlatformDetection =
    if ("custom-runtime.json" in context.resources)
      DefaultPlatformDetection(100, listOf("custom-runtime.json found"))
    else DefaultPlatformDetection(0)

  override fun entrypoints(context: PlatformContext, options: PlatformOptions): Set<String> =
    setOf("example/Bootstrap")

  override fun configure(
    context: PlatformContext,
    options: PlatformOptions,
    target: PlatformConfiguration,
  ) {
    target.keepResource("custom-runtime.json")
    target.keepClassNameOnly("example/Bootstrap")
    target.excludeMethodFromVirtualization("example/Bootstrap", "tick", "()V", "custom hot loop")
  }
}
```

Platforms may return constrained extensions from `Platform.extensions()`. `AnnotationPolicyProvider`
maps third-party binary annotations to `NO_OBFUSCATION`, `RENAME_ONLY`, `KEEP_NAME`, `VIRTUALIZE`,
or `HOT_PATH` without adding them to `obfaryn-annotations`. `ResourceContributor` adds non-class JAR
entries, while `ClassContributor` adds complete compiled class files. Added classes enter the normal
Obfaryn pipeline and therefore participate in renaming, package flattening, body transforms, frame
calculation, and verification.

`ArchiveContributor` supports `MERGE` and `EMBED_AS_RESOURCE`. Merge rejects duplicate entries,
signed archives, `module-info.class`, and multi-release entries; manifests are not copied. Embedded
archives require an explicit resource path and are treated as data. `PlatformPackages` supplies ordinary user-defined recipes and their ASM transformers through the shared registry. Source compilation belongs to the extension implementation.

## Transformer extension API

For complete beginner-friendly implementation and launcher examples, see the [API development guide](obfaryn-api/README.md). It explains dependencies, contexts, platform providers, literal algorithms, and validation.

External extensions implement `Transformer` and `PipelineConfigurer` from `obfaryn-api`; the launcher passes them to core. String encryption, number obfuscation, control flow, constant-field conversion, and metadata stripping live in `obfaryn-transformer`. Its project dependencies are API and the small runtime-template module (it also uses ASM); it does not depend on core or a platform. Existing package names are retained; `obfaryn-standard` exposes the standard parts transitively, while core has no transformer dependency.

Renaming, virtualization, integrity and standard recipe assembly live in `obfaryn-standard`. Core executes user-defined API recipes independently. See [assembly contracts](docs/assembly.md).

```kotlin
import com.peco2282.obfaryn.api.transformer.PipelineConfigurer

val extension = PipelineConfigurer {
  // Create stateful passes here to avoid sharing state across runs.
  val customTransformer = CustomStringTransformer() // id = "string-encryption"
  if (this[customTransformer.id] != null) {
    replace(customTransformer.id, customTransformer)
  } else {
    this += customTransformer
  }
}

Obfuscator(config = config, pipelineConfigurers = listOf(extension))
  .obfuscate(input, output)
```

`registry["id"]` returns a registered pass or `null`. `add` / `+=` reject duplicate IDs; `disable` rejects unknown IDs; `replace` requires an existing ID and a matching replacement ID. Disabled standard passes are not registered. Configurers run in list order after the legacy `configurePipeline` callback, before missing dependencies and cycles are validated. Dependencies take precedence over numeric order; ready passes are selected by `order`, then ID. The last replacement wins.

A `PipelineConfigurer` built this way only works when embedded in a launcher that calls `Obfuscator(...)` directly, or in a Gradle build script's `pipeline { }` block. For a module distributed as a JAR (no launcher of your own), expose the same registry-only edits through `TransformationPackageProvider`/`--package`/`packageIds` instead — ServiceLoader-discoverable, explicitly selected by `id`, and installing the provider's JAR never runs it implicitly — simply ignore the `context` parameter `TransformationPackage.configure` receives when a recipe only needs the registry. See the [example provider](examples/custom-extension/src/main/kotlin/example/extension/ExamplePackage.kt). Run `obfaryn list-extensions [--extension JAR]` or Gradle's `listObfarynExtensions` task to confirm which platform and package provider IDs a given classpath actually exposes, without transforming anything.

Custom body transforms should consult `context.transformationPolicy.canTransformBody(owner, method)`, as the standard body transforms and method metadata stripping do. Class/field metadata stripping consults `canTransformMetadata(owner)`; constant conversion consults `canTransformConstant(owner, field)`. The two additional methods default to allowing changes and preserve SAM construction. Custom contexts allow all transformations by default. Policies are advisory, not enforced guards around ASM mutation. Existing annotation semantics, including `@HotPath`, are unchanged.

### Custom number expressions

Implement the `obfaryn-api` interface `NumberObfuscationStrategy`: `generateInt(value, random)` and `generateLong(value, random)` only generate expressions. The default `generateFloat` / `generateDouble` methods reuse these integer expressions with raw-bit conversion, preserving signed zero and NaN payloads. Override them for dedicated floating-point expressions. Return `null` to skip a constant, or fresh non-empty `InsnList` instructions pushing the original JVM value without disturbing the stack or locals. Branches require valid frames; runtime dependencies are not bundled.

Target selection is separate: `NumberObfuscationSelector.shouldTransform(site, random)` receives context, owner, method, instruction and value for annotation checks or sampling. Treat these ASM nodes as read-only. The transformer checks body policy first, then selection, dispatches by type, and replaces instructions. `DefaultNumberObfuscationSelector` skips integer/long constants from -1 to 1; `DefaultNumberObfuscationStrategy` only generates the three standard expressions. Use `selector = NumberObfuscationSelector { _, _ -> true }` to include small constants.

```kotlin
val passes = transformers {
  number {
    strategy = MyNumberStrategy()
    selector = NumberObfuscationSelector { site, random ->
      site.method.name != "hotLoop" && random.nextInt(100) < 70
    }
  }
  string { codec = MyStringCodec() }
}
```

Import `NumberObfuscationSelector` from `com.peco2282.obfaryn.api.transformer`. Core configuration exposes `numberStrategy` / `numberSelector`; Gradle exposes `number { strategy = ...; selector = ... }`. Constant fields are extracted before expression generation; field exclusions belong in the constant transformation policy.

### Custom string encryption algorithms

Implement `StringEncryptionCodec` from `obfaryn-api`, pairing `encrypt(value, key): StringEncryptionResult` with `generateDecryptor(owner, method)`. Codec implementations need only depend on the API module. Select one with `string { codec = MyCodec() }` in the standard pass builder, or register `StringEncryptionTransformer(java.util.Random(10), MyCodec())` through a `PipelineConfigurer`.

The decryptor is generated once per class that needs it. Decoded literals are lazily cached in fixed per-class slots and interned to preserve JVM literal identity. Repeated reads use an atomic cache lookup; concurrent first reads may decode more than once. Oversized encoded payloads are split into legal constant-pool chunks and assembled only on a cache miss. Cache storage grows with the number of transformed literal sites, and plaintext remains reachable after first use. Custom decryptors must be deterministic and safe for concurrent invocation. Its arguments are the encrypted result's `payload: String` and effective `key: Int`, and it returns the original string. Preserve the supplied `MethodNode` name, descriptor and access flags; emit instructions, max locals/stack, and stack map frames for branches unless the host enables frame recomputation. Any external runtime dependencies must be available in the output application's environment; codec implementation classes are not automatically bundled.

`codec` defaults to `RollingStringEncryptionCodec()`, which masks UTF-16 code units using keyed state updates and ciphertext feedback. It preserves isolated surrogates and NUL characters. This is obfuscation, not cryptographic secrecy: decoding code and keys remain in the output. `XorStringEncryptionCodec()` remains available for compatibility. Standard and custom algorithms use the same interface and execution path; the encrypt-only `StringEncryptionStrategy` has been removed. Core's `stringEncryptionStrategy` and Gradle's `string.strategy` also accept `StringEncryptionCodec`. `encrypt` runs during obfuscation; `generateDecryptor` emits the runtime decoding body rather than decoding a value inside the obfuscator. Annotation-based body policies still take precedence.

### Standard pass builders

`obfaryn-transformer` provides `TransformersBuilder` and public `StringBuilder` / `NumberBuilder` / `MetadataBuilder` interfaces with internal implementations:

```kotlin
import com.peco2282.obfaryn.transformer.builder.transformers

val passes = transformers {
  string {
    codec = com.peco2282.obfaryn.transformer.RollingStringEncryptionCodec()
    includeConstantFields = true
    random = java.util.Random(10)
  }
  number { includeConstantFields = false }
  metadata { stripDebugInfo = true }
}
```

`string()` and `number()` snapshot their options when registered. `includeConstantFields` defaults to `true`; `build()` adds at most one shared constant-field preprocessor for the requested value types. No pass is added for an unrequested type. Duplicate string/number registrations and conflicting manual constant preprocessors are rejected. The old `constants {}` / `ConstantsBuilder` / `ObfTransformers.constants*` entry points are replaced by these options; move strategy/random arguments into `string {}` or `number {}`. Create a builder and passes per execution; repeated `build()` calls snapshot the list but reuse registered pass instances. Random defaults are not tied to the host seed; supply seeded `java.util.Random` instances for reproducibility. Core still validates dependencies and orders passes. To replace standard passes, use `PipelineConfigurer` and `replace` (or `add` when absent), including the preprocessor as needed.

`context.transformationInputs` supplies application scope, constant preservation and per-class Kotlin metadata stripping decisions. Core populates it from the current run, including for custom passes and filtered contexts. Unknown scope defaults to no application classes, not all classes. The legacy constructor arguments for roots, keep predicates and metadata class sets remain available; new builders need only user options. Explicit roots override context scope, keep decisions are combined, and metadata strip requests are additive. Existing annotation policy checks remain unchanged. Standard assembly is provided by `StandardPackage` in `obfaryn-standard`; core has no transformer dependency.

Virtualization selection stays explicit. `context.namePreservation` exposes live keep rules to API-only renamers, and `RenamingTransformer` publishes mappings for identity tracking and host output. A replacement renamer must rewrite all affected references, including references in excluded classes. Paper-specific callback detection remains in `platforms/paper`.

### Building bytecode with InstructionBuilder

`obfaryn-platform-kit` provides `com.peco2282.obfaryn.platformkit.asm.InstructionBuilder`, a fluent builder for a single method body's ASM `InsnList`, so custom transforms and injections can emit bytecode without juggling opcodes. A **core layer** maps 1:1 to instruction nodes (`insn`, `varInsn`, `methodInsn`, `ldc`, `jump`/`mark`/`newLabel`, …) with conveniences such as `loadThis()`, `pushInt`/`pushLong`/`pushFloat`/`pushDouble` and `invokeStatic`/`invokeVirtual`/`invokeSpecial`/`invokeInterface`. A **structured layer** hides label bookkeeping for `lookupSwitch`/`tableSwitch` (via a `SwitchBuilder` with `on`/`otherwise`), `tryCatch`, and the `ifThen`/`ifElse`/`whileLoop` helpers.

```java
InstructionBuilder b = InstructionBuilder.create();
b.loadThis()
 .fieldInsn(GETFIELD, "com/example/Counter", "value", "I")
 .pushInt(1).insn(IADD)
 .insn(IRETURN)
 .build().applyTo(methodNode);
```

`build()` returns a `BuiltMethod` bundling the instruction list and any `tryCatch` handler table; `BuiltMethod.applyTo(methodNode)` adds both at once, so the handler registration ASM keeps on the `MethodNode` (not in the `InsnList`) is never forgotten. `build()` is single-use (a second call, or any further edit, throws); `buildCopy()` returns reusable `BuiltMethod` clones with labels — including handler-block labels — remapped consistently. The builder is **not** thread-safe and performs **no** stack validation: the caller balances the operand stack, and mistakes surface in ASM's verifier / frame computation.

Kotlin gets a thin `buildMethod { … }` receiver DSL over the same builder, so there is one place to maintain (take `.instructions()` when no `tryCatch` is used):

```kotlin
buildMethod {
  loadThis()
  fieldInsn(GETFIELD, "com/example/Counter", "value", "I")
  pushInt(1); insn(IADD)
  insn(IRETURN)
}.applyTo(methodNode)
```

To edit an **existing** method body rather than append to it, `com.peco2282.obfaryn.bytecode.asm.InstructionEditor` names the two idioms a transform repeats: `snapshot(method)` copies the current instructions into a list so a loop can replace or remove as it goes without revisiting its own inserts, and `replace(method, target, …)` / `prepend(method, …)` / `remove(method, target)` splice a new sequence in. Passing a `BuiltMethod` to `replace` carries its `tryCatch` handler table across (via `BuiltMethod.insertBefore`), which hand-splicing `built.instructions()` mid-method would drop. Like the builder, the editor only moves instructions — it does not recompute frames or `maxStack`/`maxLocals`.

## Exclusions and control flow

The CLI accepts repeated `--exclude-class regex`, `--exclude-resource regex`, `--exclude-renaming regex`, and `--exclude-virtualization regex`. Regexes are **full matches** against original JVM internal class names (`com/example/Type`), resource paths, or `owner.method(descriptor)`. Invalid patterns fail before transformation.

`excludeClasses` suppresses body changes and renaming, but references to renamed declarations can still be updated. `excludeRenaming` suppresses name changes only. `excludeResources` suppresses resource transformation, although obsolete JAR signatures are still removed. Excluded entries are therefore not guaranteed to be byte-identical. In the Gradle DSL these three also group under `exclude { classes = [...]; resources = [...]; renaming = [...] }`, backed by the same values as the flat properties.

`--target-package hidden --flatten-packages` moves eligible renamed classes into a common package, including Kotlin classes with safely rewritten metadata. Kotlin nested and inner classes also receive short names while retaining their enclosing-class relationship; companion object names are preserved for Kotlin reflection. Both settings are required together. Keep rules still apply. Obfaryn conservatively preserves packages with protected structure, package-private access, unresolved same-package references, or relative resource lookups and reports a warning. It does not rewrite arbitrary class names embedded in configuration files.

`--control-flow` rewrites eligible methods into keyed switch dispatch. Transitions derive the next state from the current state using per-edge XOR or addition, and numeric payloads inside transformed blocks are decoded using that block state. This couples numeric recovery to control-flow analysis, but does not prevent symbolic recovery. Methods that cannot be flattened retain the configured numeric strategy. The additional integer operations can increase runtime cost. Constructors, class initializers, and large methods are excluded. Control flow and virtualization automatically trigger frame recomputation; external dependencies may be needed on the classpath.

Existing `tableswitch` and `lookupswitch` branches (including Kotlin `when`) can also participate in flattening. Methods rejected because of stack-carrying boundaries or reused local-slot types now fall back to shuffled basic blocks connected by direct JVM branches. No interpreter, boxing, helper calls or state dispatch is added by this fallback. Exception handlers are supported by splitting protected ranges at block boundaries while preserving handler priority; constructors and oversized methods remain excluded; annotation and class exclusions still apply.

For speed-sensitive ordinary code, use `--lightweight-control-flow` (Gradle/core: `lightweightControlFlow = true`). This enables the direct-branch layout transformation alone, overriding keyed dispatch even with strong protection. It changes physical block order without changing conditions or operand-stack transfers. Added jumps and code layout can still affect JIT compilation and throughput; near-original speed and decompiler failure are not guaranteed. Modern decompilers can reconstruct these blocks. Benchmark the actual workload before deployment; this option does not disable separately selected virtualization, string encryption or numeric obfuscation. `@HotPath` continues to suppress body transformations.

## Non-VM call indirection

`--call-indirection` (Gradle/core: `callIndirection = true`) replaces eligible static, virtual and interface calls with `invokedynamic`. Each site stores encoded owner, member and descriptor strings with its own key. A generated Java 8 helper resolves the target with the original caller's lookup and installs a `ConstantCallSite`. Decoding and method lookup occur during linkage, not on every invocation; the JVM can optimize the linked handle. This adds cold-linkage work and can affect warm performance. It is obfuscation, not a cryptographic boundary: an analyst can recover the keys and resolved handles.

The pass runs after renaming, so encoded references use final names. It requires application roots (`applicationPackages` or discovered entrypoints) and leaves bundled dependency bodies alone. Constructors, class initializers, synthetic methods, special invocations, array owners, signature-polymorphic calls and selected caller-sensitive APIs are skipped. Body policy annotations and class exclusions apply. Existing lambdas and string-concatenation bootstrap sites are preserved. The generated helper only needs the JDK; no interpreter or Obfaryn runtime dependency is shipped separately. Custom pipelines must keep this pass after all renaming and relocation. Calls can remain direct when encoded strings, code size or constant-pool growth would exceed class-file limits.

For a Paper fat JAR, start with this configurable non-VM setup:

```kotlin
obfaryn {
  platform = "paper"
  applicationPackages += "com.example.plugin"
  protection = "strong"
  lightweightControlFlow = true
  callIndirection = true
  flattenPackages = true
  targetPackage = "com.example.plugin"
}
```

Use `@HotPath` to preserve performance-sensitive bodies and `@Virtualize` only where interpreter costs are acceptable. Without virtualization annotations or explicit selectors, this configuration does not virtualize methods. For stronger flow transformations at additional runtime cost, set `lightweightControlFlow = false`; strong protection then enables keyed dispatch where eligible. `transformers { ... }` builds a list and does not register it with the Gradle plugin merely by appearing inside `obfaryn { ... }`. Use `pipeline { replace("control-flow", ControlFlowTransformer(Random(42))) }` to replace an enabled pass; use `add` for new IDs. CLI output, JSON reports and Gradle logs include per-pass metrics such as `indirectedCalls`, `rearrangedMethods` and `dispatchedMethods`.

To disable existing `@Virtualize` selections for a non-VM comparison, pass `--exclude-virtualization ".*"`. In Gradle, use `virtualize { excludeMethods = listOf(".*") }` with `@file:OptIn(com.peco2282.obfaryn.gradle.VirtualizeOptIn::class)` at the top of the build script. Remove that exclusion to restore annotation-based selection.

Paper does not infer performance sensitivity from arbitrary method names such as `tick` or `onTick`. Its automatic virtualization exclusions use event annotations and actual scheduler/lifecycle contracts. Application-specific hot paths belong in annotations or explicit configuration. Core transformations have no Paper-specific name tests.

## Strong protection

Enable stronger application-scoped transformations in Gradle:

```kotlin
obfaryn {
  protection = "strong"
  applicationPackages += "com.example.plugin"
  platform = "paper" // Requires the Paper provider on the build tool classpath
}
```

The CLI equivalent is `obfaryn input.jar --protection strong --application-package com.example.plugin --classpath dependency.jar`. The core API uses `protectionLevel = ProtectionLevel.STRONG`. The default remains `standard`.

Strong protection enables control-flow transformations and ASM output validation, and recomputes frames. It does not automatically select methods for virtualization. Use `@Virtualize` for explicit selection; existing method-pattern settings remain supported. It requires explicit application roots or roots discovered from platform/manifest entrypoints. Bundled classes outside those roots are excluded from body and name transformations; references to renamed application types are still updated. Literal settings and Kotlin metadata policies remain configurable. Package flattening is configured separately.

Strong protection writes `<output-name>.virtualization.json` beside the output, unless `virtualizationReport` supplies another path. Explicit selections retain the configured selection mode, including strict failures for unsupported methods. Zero virtualized methods is valid. `@HotPath`, `@NoVirtualize` and user exclusions can exclude methods from virtualization.

Paper applies conservative performance exclusions to method-pattern selections by default. Explicit `@Virtualize` annotations override these Paper exclusions. To disable the exclusions for pattern selections, set `platformOptions["virtualization-protect-hot-paths"] = "false"` in Gradle or pass `--platform-option virtualization-protect-hot-paths=false` to the CLI. This removes Paper's automatic lifecycle, event, scheduled-task, and transitive-call exclusions; entrypoint name and descriptor protection still applies. User exclusions and source `@HotPath` directives still apply. This can substantially increase tick costs; measure a representative workload before deployment.

Constructors, monitors, and other unsupported patterns can remain readable. Review the report for each sensitive method. VM conversion adds execution and memory costs; validate on a representative server workload. JVM validity or a decompiler failure alone does not prove equivalent behavior or resistance to analysis. Publish the output JAR without the mapping and analysis reports, which contain original names.

Two optional JDK 21 helpers support validation:

- `java -Xverify:all scripts/VerifyClasses.java output.jar dependencies.txt com.example.plugin` loads classes without initialization and checks their declared members. `dependencies.txt` contains one dependency path per line; use the destination package after relocation. This does not exercise plugin lifecycle or gameplay.
- `java -cp "obfaryn-cli/build/install/obfaryn/lib/*" scripts/RemapTestClasses.java output.mapping.txt original-test-classes remapped-test-classes` updates compiled test references using the output mapping. Run the same tests against the original JAR and the remapped tests against the output JAR with its runtime dependencies. Test assertions and method bodies are preserved apart from symbol references; string-based reflection needs separate handling.

`java -Xmx512m -cp "obfaryn-cli/build/install/obfaryn/lib/*" scripts/BenchmarkStringLiterals.java` compares legacy XOR decoding, rolling-state decoding, and cached rolling-state literal reads on generated Java 8 classes. Build `:obfaryn-cli:installDist` first and run with JDK 21. It reports warm-read latency and thread allocations; it does not measure startup, cold misses, full transformation pipelines, or application performance.

## Method virtualization

Prefer `@Virtualize` on selected classes or methods. Pattern-based selection is experimental and requires `@file:OptIn(VirtualizeOptIn::class)` in the Gradle Kotlin DSL:

```kotlin
@file:OptIn(com.peco2282.obfaryn.gradle.VirtualizeOptIn::class)

obfaryn {
  virtualize {
    methods = listOf("com/example/logic/Calc\\.compute\\(I\\)I")
    excludeMethods = listOf("com/example/logic/Calc\\.tick\\(.*")
    runtimeGroupSize = 8
    mode = "strict" // strict or eligible
    analyzeOnly = false
    report = "build/reports/obfaryn/virtualization.json"
  }
}
```

The CLI equivalents are `--virtualize-method regex`, `--exclude-virtualization regex`, `--virtualization-runtime-group-size N`, `--virtualization-mode strict|eligible`, `--virtualization-analyze-only`, and `--virtualization-report path`. Explicit exclusions take priority. `strict` fails before transformation if any selected method is unsupported. `eligible` leaves unsupported methods as JVM bytecode and warns. Analysis-only mode creates no JAR, mapping, runtime, or bridges.

To make "this core method must stay virtualized" a build-time contract, add `--require-virtualized regex` (repeatable; `virtualize { requireMethods = listOf("...") }` in Gradle). Each regex, matched against the original `owner.method(descriptor)` identity, must match at least one selected *and* eligible method or the build fails. This guards against a core method silently dropping out of virtualization — a renamed or removed selector, a deleted `@Virtualize`, or a method that became build-time ineligible — which `--virtualization-mode strict` does not catch on its own (strict still passes as long as some other method is selected). It has no effect when unset.

A `@Virtualize` on a class or method does not reach the logic you write *inside a lambda*: the compiler lowers each lambda to a separate synthetic body, so its code ships in plaintext unless you hand-extract it to a named method. `--virtualize-follow-lambdas` (`virtualization { followLambdas = true }` in Gradle, `virtualizeFollowLambdas` on the config) closes that: it also virtualizes the synthetic bodies of lambdas and SAM conversions created inside a selected method, found by owner analysis over original identities — the `LambdaMetafactory` implementation handle of an `invokedynamic` lambda and `EnclosingMethod`-tagged synthetic classes such as `object : Runnable` — and followed transitively, so the selection survives renaming. A lambda is left alone when its enclosing method is not selected (so `@HotPath`/`@NoVirtualize` on the enclosing method propagate to it), when a user exclusion matches it, or when its body calls `Obfaryn.noVirtualize()` — the per-lambda opt-out, for a single hot lambda you want to keep interpreter-free. That marker is a no-op stripped from the output, so nothing references it (a lambda expression cannot carry `@NoVirtualize`, which is why the opt-out is a call). It requires virtualization to be enabled and is off by default.

String encryption's own runtime decryptor is ordinary bytecode. `--virtualize-decoders` (`virtualization { decoders = true }` in Gradle, `virtualizeDecoders` on the config) virtualizes that injected decoder itself — v1 covers the per-class string decryptor — so the plain, reversible decode routine is no longer present in the shipped bytecode: a tool that recovers values by lifting or emulating the shipped decoder meets a virtual program instead. Be clear about what this does *not* do: with the built-in open-source codec it does not by itself defeat static recovery, because the decode algorithm is public and the per-site key material stays at the call sites, so a source-aware attacker can still reimplement decode (a static-recovery reproduction recovers the same strings with and without the flag). Its protective value is realized with a non-public codec — where the shipped decoder is the only implementation of the algorithm — and alongside hiding the key/tweak material; the built-in string crypto remains a low-effort sieve, not cryptographic secrecy. It runs as a later pass (after the decoder is injected, before renaming) in eligible mode, so a decoder that cannot be encoded simply keeps its bytecode. Because each decryptor already caches per site, the interpreter runs only on the first access of each string literal and steady-state cost is unchanged. It requires string encryption and is off by default.

`@HotPath` excludes latency-sensitive methods from virtualization. `@NoVirtualize` opts a class or method out of virtualization alone while still applying string encryption, numeric obfuscation, control flow and the other body passes; a method `@Virtualize` overrides a class `@NoVirtualize` and a method `@NoVirtualize` overrides a class `@Virtualize`. `@KeepName` retains the name only; `@RenameOnly` allows renaming but suppresses body passes; `@NoObfuscation` suppresses both. These binary-retained annotations add no runtime dependency. Method annotations can override class-level `@HotPath`, `@RenameOnly`, `@NoVirtualize`, or `@Virtualize`; class-level `@NoObfuscation` is final. Contradictory annotations on the same declaration, including `@Virtualize` with `@NoVirtualize`, fail validation.

These policy annotations are build-time only, so they are **stripped from the output by default** — they are invisible to runtime reflection yet would otherwise let `javap`/decompilers read which methods were protected. Keep them with `--keep-obfuscation-annotations` (Gradle `keepObfuscationAnnotations = true`), or keep/strip individual annotation types with `--keep-annotation`/`--strip-annotation` (Gradle `keepAnnotations`/`stripAnnotations`); a keep entry overrides every strip source. The Gradle DSL also groups these under `annotations { keepObfaryn = true; keep = [...]; strip = [...] }`, backed by the same values.

Repeated annotation stacks can be bundled. Annotate your own `annotation class` with `@ObfuscationBundle` alongside the policy annotations it should stand for, and using that one annotation applies the whole set:

```kotlin
@ObfuscationBundle
@Protection(stringEncryption = ProtectionMode.ENABLED, callIndirection = ProtectionMode.ENABLED)
@HotPath
annotation class SecureHot

@SecureHot fun compute() { /* resolved as if @Protection(...) @HotPath were written here */ }
```

The bundle declaration must be in the input or on the classpath and retained in bytecode (`BINARY`/`RUNTIME`). Expansion is opt-in (only `@ObfuscationBundle`-marked annotations expand), carries fixed argument values, recurses into nested bundles, and lets an annotation written directly on a declaration win over the same one a bundle contributes. A bundle only composes annotations a pass already understands; it does not create new transformation behavior.

A composite is an ordinary user annotation, so by default its own usage rides through to the output (unlike Obfaryn's own policy annotations). Declare `@ObfuscationBundle(strip = true)` to have Obfaryn remove, from the shipped artifact, everything that bundle contributed to each node — the composite usage itself and the annotations it expanded into — after expansion and resolution have read them, leaving no map of which members you marked. Annotations you wrote directly on a node are untouched. Removal is by descriptor and output-wide, so a non-Obfaryn annotation a `strip = true` bundle carries is removed wherever it appears; keep such a type elsewhere with `--keep-annotation` (an explicit keep overrides a bundle strip). The default `strip = false` keeps the composite.

```kotlin
@HotPath
fun monitorEntities() { /* frequently called: keep JVM bytecode */ }

@Virtualize
fun determineMatchResult(): Int = 1 // select an infrequent, sensitive method

@RenameOnly
fun updateProjectilePositions() { /* rename without changing the body */ }

@NoObfuscation
fun externallyReferencedEntryPoint() { /* keep the name and body */ }
```

Paper excludes lifecycle callbacks, `@EventHandler`, `Runnable`/`BukkitRunnable.run()V`, and methods they call within the JAR. The analysis report (schema version 2) lists policy exclusions and reasons. Use `@HotPath` or an explicit exclusion for other frequently called methods.

The compiler translates supported bytecode into a typed, block-based IR; its verifier checks locals, branches, stack bounds, value kinds, and merge points. The output JAR contains interpreters and integer-ID bridges for selected field, invocation, cast, array, and constructor operations. Obfaryn itself is not needed at runtime. Supported values include int-like, reference, float, long, double, and void returns. Arrays, branches, loops, dense and sparse switches, class literals, typed exception handlers, finally blocks, throws, and selected calls are supported. Method-body constructors, class initializers, monitors, arbitrary uninitialized objects and legacy subroutines are not virtualized. Only straight-line `NEW → DUP → arguments → invokespecial <init>` constructor calls meeting safety checks can become bridges.

The IR retains JVM local indexes; long and double advance the index by two. Float and double values use raw-bit storage so negative zero and NaN reach bridges intact. Decoded programs are cached lazily, and small execution frames are reused per thread. Layouts may reorder blocks, make fallthrough explicit, invert conditions, and fuse selected constant arithmetic operations. These fusions currently cover addition and multiplication with constants, rather than arbitrary generated handlers.

`runtimeGroupSize` must be positive and defaults to 8. Groups stay within the original package to preserve access. A value of 1 creates a runtime per method but increases class count and memory use; 16–32 favors lower overhead. Seeded layouts produce reproducible output for the same input, settings, seed, and tool version. Runtime code and keys remain analyzable; virtualization does not guarantee cryptographic secrecy.

A virtualized method runs through an interpreter instead of JIT-compiled bytecode, so calling it costs meaningfully more than the original; this is the expected trade-off, not a defect. A local, synthetic measurement (same JVM, 500,000 interleaved warmup calls then 500,000 interleaved measured calls to a virtualized vs. a plain method with identical logic — branches, a loop, array access, a nested call, a typed exception handler) found roughly a **60× median (p50) latency increase**, with the tail (p99) 60–100× and noisier across runs. Treat this as an order-of-magnitude expectation for a similarly-shaped method, not a guarantee for any specific one: actual overhead depends on the method's own shape (loop-heavy methods interpret more instructions per call) and the host JVM/JIT. This is exactly why `@Virtualize` is explicit and opt-in per method, and why `@HotPath` exists to exclude latency-sensitive methods — virtualize infrequently-called, sensitive logic, not hot paths.

Each runtime group varies instruction IDs, word width, slot layout, header and mask positions, branch-table shape, and encoding keys. Unused words are randomized and contribute to subsequent decoding state. Bridges live as synthetic static methods in the original caller class, use ordinary JVM access instructions, and follow later renaming. The runtime is still specialized from a Java template; method-to-program correspondence remains recoverable by analysis.

To inspect eligibility without creating an output JAR:

```shell
obfaryn input.jar --virtualize-method 'com/example/.*' --virtualization-analyze-only --virtualization-report virtualization.json
```

Reports contain original symbols; treat them as build information rather than public artifacts.

The JSON report includes schema version 2, analyzed/selected/eligible/rejected counts, policy exclusions, per-method reasons with instruction positions, opcode and reference summaries, estimated VM instruction counts, and bridge counts. When a run (not analyze-only) virtualizes methods, it also carries a `skipped` array and `skippedCount` for selected, eligible methods the transform could not apply after encoding — currently only `OVERSIZE_PROGRAM`, a method whose encoded VM program overflowed the constant-pool string limit (`eligible` mode keeps its original bytecode) — so the report reflects what was actually virtualized, not only pre-transform eligibility. Labels, frames, and line-number nodes are excluded from instruction counts. Selection matching no methods and selection yielding no eligible methods are reported separately.

## Offline JAR integrity verification

Supply **both** RSA keys to enable integrity protection:

```shell
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out private.pem
openssl pkey -in private.pem -pubout -out public.pem
obfaryn input.jar -o output.jar --integrity-private-key private.pem --integrity-public-key public.pem
```

The Gradle extension and core configuration use `integrityPrivateKey` and `integrityPublicKey`. The private key must be unencrypted PKCS#8 PEM/DER, the public key X.509 SubjectPublicKeyInfo PEM/DER, and RSA keys must be at least 2048 bits. Mismatched keys fail before output. Keep the private key outside source control and distributed JARs. The Gradle DSL groups the integrity and key-material knobs under `integrity { privateKey = "..."; publicKey = "..."; keyBinding = "key"; chainedKeys = "linear"; splitKeyMaterial = true }`, backed by the same values as the flat `integrityPrivateKey`/`integrityPublicKey`/`integrityKeyBinding`/`chainedKeys`/`splitKeyMaterial` properties.

Obfaryn signs a SHA-256 list of final JAR entry paths and contents with SHA256withRSA and embeds only the public key. Verification runs at the first eligible class initialization and throws `SecurityException` for altered, missing, added, or duplicate files. The two integrity metadata entries are excluded from their own hash list. Directory entries, compression method, and timestamps are not checked. Signed input cannot be processed again, and at least one non-excluded class is required. Verification needs a file-backed JAR, with no server or Obfaryn runtime. It does not continuously monitor files or memory. An attacker who can replace the verifier and embedded public key can bypass it. When the anchor class's code source does not resolve to the sealed JAR — an exploded/unpacked plugin or classes directory, a non-`file` location, or a launch path that loads the plugin by a path other than its real JAR (for example a server that side-loads plugins) — the `SecurityException` message says so explicitly and distinguishes it from a JAR that opened but was never sealed, so an unverifiable launch path is not mistaken for tampering. Seal and deploy the real JAR on the path the runtime actually loads.

Environments that transform JARs after Obfaryn writes them must sign the final deployable artifact or the check will fail. Standard `jarsigner` is an alternative, but an application then needs to read every protected entry and pin a trusted certificate or public key; a signature by itself does not reject every unsigned addition.

### Binding the integrity digest to decryption keys

By default the integrity check is a standalone verifier: an attacker who NOPs the single `verify` call disables it and the rest of the obfuscation still decodes. `--integrity-key-binding key` (Gradle/core `integrityKeyBinding = "key"`) couples the digest to the string-encryption key instead. Obfaryn computes a whole-archive build digest `D_build` (over every entry except the integrity metadata and the key-material carriers), folds it into the effective key through the existing per-build key-mixer, and a runtime `keySeed()` recomputes the same digest from the running JAR. The term is load-bearing: the stored key is `trueKey ^ secret` and the carrier holds `secret ^ D_build`, so removing the `keySeed()` term or tampering with any digested entry yields a wrong key and garbled strings rather than a check that can simply be deleted. `key` requires integrity keys and a file-backed sealed JAR (the same launch-path requirement as verification) and is bypassed under dry-run; `off` (default) and `detect` leave output byte-identical to builds without the option. This raises the cost of reversing a single decryption site in isolation — it now requires faithfully recomputing the whole-archive digest — but it is not a secrecy or anti-tamper guarantee, and an attacker who re-derives the digest can still recover keys. Custom recipes can provide their own binding through the `KeySeedSource` extension point. Number obfuscation emits inline arithmetic with no runtime key, so it is not bound.

### Chaining decryption keys to execution order

`--chained-keys linear` (Gradle/core `chainedKeys = "linear"`) binds string-decryption keys to execution order, so a decode lifted out of its normal flow — one site copied into a scratch program, or the decoder invoked headlessly — recovers the wrong key. Within each straight-line run of two or more decode sites in a method, Obfaryn threads a hidden `long` accumulator: it stores each site's key folded against the run's build-time accumulator value and XORs the live accumulator back in at the call site, so an in-order run cancels the two and decodes exactly as before, while a site reached with the wrong accumulator gets a corrupted key. `off` (default) is byte-identical to builds without the option. The OSS accumulator mixes only per-build constants, so an analyst can fold it away; it is the execution-order plumbing, and the `KeyChainMixer` extension point lets a paid-tier provider fold real decoded values into the accumulator so a later site's key cannot be recovered without actually decoding the earlier ones in order. This raises the cost of lifting a single decode out of context; it is not secrecy and does not survive whole-program normalization. Only the straight-line `linear` mode is implemented; a cross-block `dominator` mode is reserved. As with key binding, number obfuscation has no runtime key and is not chained.

### Splitting key material across shards

`--split-key-material` (Gradle/core `splitKeyMaterial = true`) exposes a `KeyShardWriter` through `AssemblyContext.keyShards` that disperses a shipped decryption-key resource across several XOR shards — there is no single key resource to lift — and lets a provider codec bind the reassembled key to a runtime-context term (a value injected at startup, the integrity digest, a debugger-detection result) so a decode lifted out of its normal flow or run headlessly recovers the wrong key. `false` (default) is byte-identical. The standard pipeline ships no key resource of its own, so the flag has no effect on a standard build on its own; it is a seam for provider codecs such as the paid-tier `pro:hardened-*` string, number and call protections. XOR reassembly is a pure function an analyst can follow — the weak base — with the strength coming from the provider's runtime-context binding. It raises the cost of lifting the key; it is not secrecy by itself.

## Safety and current limits

- Retained Kotlin metadata is rewritten for supported formats; unsupported metadata fails before output. Test reflection and metadata-dependent frameworks in the target runtime.
- Reflection protection uses resolved declaring classes rather than global member-name matches. Unresolved reflective member targets produce a warning and require explicit keep rules. Names stored in configuration may also require explicit keep rules. Paper/manifest entrypoints and ServiceLoader names receive built-in protection.
- Reflective *field-name* serializers (Gson, Jackson and similar) that map wire keys to a class's declared field names — by enumerating its fields, not by a literal field name the reflection scanner can read — are not detected automatically, because the bytecode carries no name token to key on. After renaming, a serialized field with no explicit wire-name annotation no longer matches its key and is silently read back as the type's default (`0`/`null`/empty) rather than raising an error. Give each serialized model field an explicit wire-name annotation (`@SerializedName`, `@JsonProperty`) or a `--keep` covering the model's members; a field whose key already comes from such an annotation is unaffected, because the key lives in the annotation value rather than the field name. Verify a serializer-backed model in the target runtime, as with Kotlin metadata and `kotlinx.serialization`.
- `kotlinx.serialization` resolves a serializer **reflectively** whenever the concrete type is not named at the call site — through a `@Serializable` class's generated `Companion`/`$serializer` infrastructure. The ubiquitous Ktor `ContentNegotiation` path (`call.respond(value)`, `call.receive<T>()`) and `Json.encodeToString(value)` both take this route. Renaming such a model then makes the lookup fail at runtime (`Serializer for class '…' is not found`), even under Kotlin-metadata rewriting, because the lookup keys on the renamer-fragile serializer infrastructure rather than on metadata alone — the same reason `kotlinx.serialization` ships ProGuard/R8 keep rules. Keep the serializable models (`--keep 'com.example.model.**'`), or resolve serializers explicitly at the call site (`Json.encodeToString(Thing.serializer(), value)`), which avoids the reflective path. `scripts/verify-ktor-runtime.py` exercises a real Ktor/Netty server using this pattern and confirms it survives the OSS strong recipe and the Pro provider (both `encrypt-classes` modes) when the models are kept.
- Frameworks that read **method parameter names** by reflection depend on the `MethodParameters` bytecode attribute, which the recipe strips by default (`metadata { stripMethodParameters = true }`). Spring MVC is the common case: `@PathVariable`/`@RequestParam`/`@RequestHeader` without an explicit name, and constructor-bound `@ConfigurationProperties`, infer the binding name from that attribute. After stripping, the binding name is unavailable and the request fails (`Name for argument … not specified, and parameter name information not available via reflection`). Keep the attribute with `--keep-method-parameters` (Gradle `metadata { stripMethodParameters = false }`), or name each binding explicitly (`@PathVariable("msg")`). `scripts/verify-springboot-web-runtime.py` exercises a real embedded-Tomcat `@RestController` REST app (request mapping, path and body parameters, Jackson HTTP conversion) and confirms it survives the OSS strong recipe and the Pro provider with the attribute kept.
- JPQL/HQL and other **string queries that name entities and properties** (`from Customer where name = :n`) are string literals in the bytecode; string encryption decrypts them back to the original text at runtime, so they resolve only when the named entity class (JPQL uses its default simple class name) and property names are kept. An `@Entity` whose fields are renamed stays internally consistent for Hibernate's own mapping and generated DDL — reflective state access and column names follow the surviving field names — but a JPQL string still references the original names. Keep the entity package, or build queries through the JPA Criteria/metamodel API instead of name strings. `scripts/verify-jpa-hibernate-runtime.py` exercises Hibernate ORM against H2 (schema generation, persist, find-by-id, a JPQL entity+property query) and confirms it survives the OSS strong recipe and the Pro provider (both `encrypt-classes` modes) with the entities kept.
- Multi-release JAR versioned classes are retained only when Obfaryn can rule out references to renamed application packages; otherwise processing fails.
- VM support covers selected bytecode patterns, not every JVM instruction. VM hardening and performance budgets remain future work. Resistance is not asserted from apparent complexity: a candidate strength feature is evaluated for recovery cost against measured runtime/size cost before shipping, and the honest limits of each evaluation are recorded. See [Protection-strength evaluation](docs/strength-evaluation.md).
- Integrity protection detects changes according to its signed manifest; a self-contained JAR cannot guarantee that modification or reverse engineering is impossible.
- A `module-info.class` present in the input has its `exports`/`opens`/concealed-package entries rewritten under `--flatten-packages`, matching where application classes actually relocate; `uses`, `provides` and the module's main class already follow renamed classes independently of flattening. `requires` directives and the module's own declared name are never rewritten, by design. A minimal named-module case is covered by a repeatable regression that runs the obfuscated module on the module path — its rewritten `provides`/`uses`/`exports` must still resolve for a `ServiceLoader` provider to load and run — but broader module-path scenarios are not separately validated.

### Customizing the built-in pipeline

```kotlin
val obfuscator = Obfuscator(
  config = ObfuscationConfig.lightweight().copy(seed = 42),
  configurePipeline = {
    add(MyTransformer())
    // replace("rename", MyRenameTransformer()) // retain the same ID
    // disable("rename")
  },
)
val result = obfuscator.obfuscate(input, output)
println(result.transformerReports)
```

`lightweight()` disables string and number body transformations while retaining renaming
and metadata cleanup. Existing constructor defaults remain unchanged. Pipeline edits apply
to fresh built-in passes on each invocation; disabled configuration options do not create passes.
Duplicate IDs, unknown replacement/removal IDs, missing `Transformer.requires` dependencies,
and dependency cycles fail before passes execute. Dependencies take priority over numeric
`order`; otherwise ordering uses `order` then ID. Custom passes can return metrics and warnings
from `report()`. Built-in result counters and mapping output describe built-in passes only;
a custom renamer must provide its own mapping. The existing full-list constructor remains available.

`@HotPath` now excludes string, number, control-flow, and virtualization body transformations.
On a class it also prevents constant-field extraction. A method-level `@Virtualize` can override
a class-level `@HotPath`. Platform callback detection continues to exclude virtualization only.
# Extending transformations

Custom passes can be registered directly in the Gradle DSL. The block runs against a fresh registry for each execution; construct stateful transformers inside it.

```kotlin
import com.peco2282.obfaryn.api.transformer.*

obfaryn {
  pipeline {
    add(MyTransformer())
    // disable("number-obfuscation")
    // replace("string-encryption", MyStringTransformer()) // retain the ID
  }
}
```

Passes declare mandatory predecessors with `requires`, and optional ordering with `before` / `after`. Missing optional IDs are ignored; all ordering cycles are rejected before execution. Numeric `order` breaks ties between ready passes. Set `requiresFrameRecomputation = true` when a custom pass needs new stack map frames; supply dependency JARs through `classpath` when needed.

Use `context.forEachTransformableMethod { owner, method -> ... }` to visit a snapshot of methods permitted by the body policy, and `owner.uniqueMethodName("helper")` to find an unused helper name. These helpers do not validate arbitrary bytecode edits or register runtime dependencies. Generated methods must still have valid bodies and stack/local limits.

Mix numeric generators and sample eligible sites without replacing literal discovery:

```kotlin
import com.peco2282.obfaryn.api.transformer.*
import com.peco2282.obfaryn.transformer.*

obfaryn {
  number {
    strategy = WeightedNumberObfuscationStrategy(listOf(
      WeightedNumberStrategy(DefaultNumberObfuscationStrategy(), 3),
      WeightedNumberStrategy(MyNumberStrategy(), 1),
    ))
    selector = DefaultNumberObfuscationSelector() and NumberObfuscationSelector.probability(0.75)
  }
}
```

`MyTransformer`, `MyStringTransformer` and `MyNumberStrategy` above are user implementations. Weights must be positive; the selected strategy returning `null` skips the constant without retrying. Float/double overrides are preserved. Selection uses the supplied random source and is reproducible with a fixed seed and unchanged configuration. More variants alone do not guarantee stronger resistance to analysis.
