# Assembling Obfaryn

[日本語](assembly.ja.md)

The engine and the standard distribution are separate dependencies. Extensions can be built outside this repository with **only `obfaryn-api`**. There is no central list of permitted user packages, transformer classes, or custom feature IDs.

Use this guide according to your integration point:

| You want to… | Read |
| --- | --- |
| Define a recipe inside one application | [Define a recipe](#define-a-recipe-in-your-own-project) |
| Publish a reusable extension JAR | [Discover an extension JAR](#discover-an-extension-jar) |
| Load an extension from the CLI or Gradle | [CLI](#cli) or [Gradle](#gradle) |
| Implement renaming, policies, or output hooks | [Dedicated tools and advanced contracts](#dedicated-tools-and-advanced-contracts) |
| Confirm the assembled result | [Validation](#validation) |

The key boundary is simple: API defines contracts, core executes them, and standard supplies the built-in recipe. Installing an extension makes it discoverable; it does not select or execute it.

| Module / contract | Responsibility |
| --- | --- |
| `obfaryn-api` | Transformer, recipe, platform, mapping, policy and lifecycle contracts |
| `obfaryn-core` | Archive I/O, assembly, ordering, identity tracking, budgets, verification and reports; no dependency on `obfaryn-transformer` or `obfaryn-standard` |
| `obfaryn-transformer` | Optional standard transformations and builders |
| `obfaryn-standard` | Standard recipe, renaming, virtualization, integrity tools and the configured `Obfuscator` facade |
| Platform provider | Environment detection, compatibility rules, generated content and dedicated recipes |
| CLI / Gradle | User configuration and explicit extension selection |

Existing `com.peco2282.obfaryn.core.Obfuscator`, configuration, renamer and VM type names are retained, but those specialized classes now live in **`obfaryn-standard`**. Consumers using them must change their dependency from `obfaryn-core` to `obfaryn-standard`. The core engine is `TransformationEngine`.

## Define a recipe in your own project

Depend on `com.peco2282.obfaryn:obfaryn-api:<version>` using your configured Maven repository. Define a transformer implementing `Transformer`, then group parts with:

```kotlin
import com.peco2282.obfaryn.api.assembly.TransformationPackage

val myPackage = TransformationPackage { assembly, pipeline ->
  // Construct stateful parts here: the recipe may be reused across runs.
  pipeline.add(MyTransformer(assembly.random))
}
```

A recipe can add, disable and replace passes through the same `TransformerRegistry`. The host validates unique IDs, required dependencies and cycles after all recipes and final edits. Duplicate IDs are errors; packages do not silently override one another. `before` / `after` describe optional ordering; `requires` also requires the other part to exist.

A launcher depends on core and the extension, and optionally on the standard distribution:

```kotlin
import com.peco2282.obfaryn.core.EngineOptions
import com.peco2282.obfaryn.core.TransformationEngine
import java.nio.file.Paths

val engine = TransformationEngine(EngineOptions(
  applicationPackages = listOf("com.example"),
  seed = 42L,
))
engine.transform(Paths.get("input.jar"), Paths.get("output.jar"), packages = listOf(myPackage))
```

With the generic platform and no additional platforms, an empty list runs **no transformation passes**. Selected platforms may supply their own recipes. Archive normalization, signature removal and optional verification still belong to I/O; an empty list does not promise byte-identical ZIP output. To include standard parts, add `StandardPackage()` from `com.peco2282.obfaryn.standard`. The standard `Obfuscator` facade preserves its configured default recipe; `packages = emptyList()` overrides that recipe, while `pipelineConfigurers` make final edits.

`EngineOptions` controls host scope, classpath, policies, budgets, verification and output. `StandardPackage(ObfuscationConfig(...))` selects standard transformations and their algorithms. For the complete legacy configuration surface, analysis-only execution and file-based mapping/report destinations, use the configured `Obfuscator` facade in `obfaryn-standard`.

## Discover an extension JAR

Implement `TransformationPackageProvider` with a public no-argument constructor, a stable `id`, and `create(options)`. Register its class name in:

```text
META-INF/services/com.peco2282.obfaryn.api.assembly.TransformationPackageProvider
```

Installing a provider does not execute its recipe. Hosts explicitly select IDs with `TransformationPackages.select(...)`. Providers must have unique, nonblank IDs; `none` is reserved. Provider creation receives string options; runtime assembly receives the input, shared configuration, application roots, classpath and seeded random source.

The [custom extension example](../examples/custom-extension/src/main/kotlin/example/extension/ExamplePackage.kt) compiles against API alone. It defines a namespaced body feature, respects method policy, participates in class-atomic budgets, and also exposes a platform that supplies the same recipe. It does not depend on core, transformer or standard implementations.

A module that only needs to add, replace, or disable passes through `TransformerRegistry`, without the broader `AssemblyContext` (classpath, random, output processors, class/resource exclusion), doesn't need a separate SPI for that: implement `TransformationPackageProvider` as above and ignore the `context` parameter `TransformationPackage.configure` receives, exactly as `ExamplePackageProvider` does.

## CLI

```shell
obfaryn input.jar -o output.jar --extension my-extension.jar \
  --no-default-package --package my-package --platform-option rounds=2
```

`--extension` adds a host-side JAR for the duration of the invocation; repeat it for additional extension dependencies. These JARs do not enter the application output. `--package` adds an explicitly selected recipe. Without `--no-default-package`, configured standard parts are registered first. Adding a second recipe with the same pass IDs is an error, including explicitly adding `standard` on top of the default recipe. Both the default invocation and `obfuscate` support these flags.

Use `--platform paper --also-platform my-framework` to compose platform behavior in explicit order. A tied primary automatic detection still fails; secondary platforms must be named explicitly. Contributions reject duplicate classes/resources, conflicting annotation policies fail, and duplicate transformer IDs fail before passes execute.

### Checking what an extension JAR exposes

`obfaryn list-extensions [--extension JAR]...` prints every discovered `PlatformProvider` and `TransformationPackageProvider` ID visible to the host (built-in plus any scanned `--extension` JARs), without reading an input JAR or running a transformation. Use it to confirm a module jar is actually on the classpath and its service file is correct before selecting its ID with `--platform`/`--also-platform` or `--package`.

## Gradle

```kotlin
dependencies {
  obfarynPlatform(files("my-extension.jar"))
}
obfaryn {
  useDefaultPackage = false
  packageIds = listOf("my-package")
  additionalPlatforms = listOf("my-framework")
  pipeline {
    // Final edits after user and platform packages have registered their parts.
  }
}
```

Groovy uses `packageIds = ['my-package']` and `useDefaultPackage = false`. `obfarynPlatform` loads platform and package providers without adding them to application compile/runtime dependencies. A build/convention plugin can supply a recipe directly with `transformationPackage(myPackage)` instead of service discovery. Create stateful transformers inside each recipe or `pipeline` callback.

Run `./gradlew listObfarynExtensions` to print every provider ID visible on `obfarynPlatform` (platforms and transformation packages) without running `obfuscateJar`, the Gradle counterpart of the CLI's `list-extensions`.

## Dedicated tools and advanced contracts

A platform returns `PlatformPackages { context, options -> listOf(myPackage) }` from `extensions()`. Content contributions run before recipe assembly. Execution order is explicit user recipes, selected platforms' recipes, then final pipeline configurers in list order (the build script's `pipeline { }` block(s) in Gradle, or the `pipelineConfigurers` constructor argument when embedding `Obfuscator` directly). `EngineOptions.additionalPlatforms` accepts directly defined platform objects; `CompositePlatform` also supports library composition. All selected platforms' content is contributed before their annotation aliases are applied, including aliases targeting another selected platform's contributed classes.

For a custom renamer, implement `RenamingTransformer` and publish original-input class/member mappings. The pass itself must consult `context.namePreservation` and rewrite affected references. The API exposes live class/member/resource name requirements, including platform rules and rules added by later recipes. Additional hierarchy and reflection safety remain the renamer's responsibility. The engine uses mappings to retain original method identities even when methods are reordered or descriptors change, preserve application scope after renaming, and expose mapping text. At most one renaming pass is supported per run; a replacement need not use the built-in renamer class.

`RenamingTransformer.packageMapping` (default empty) publishes original-to-new package relocations. The built-in renamer visits `module-info.class` through the same `ClassRemapper` pass as ordinary classes and overrides `Remapper.mapPackageName` from this map, so `exports`/`opens`/concealed-package entries follow package relocation (ASM's `ModuleRemapper` already routes those directives through `mapPackageName`); `uses`/`provides`/the module's main class already follow renamed classes through ordinary class-name mapping, with no `packageMapping` entry needed. A custom renamer that also relocates packages should do the same: publish an entry for a package only when it moved every class originally in it, never a partial guess, and visit `module-info.class` (it is an ordinary class node like any other) with a remapper whose `mapPackageName` consults this map. `requires` directives and the module's own declared name are never rewritten.

For a custom budgeted body pass, use `BodyFeature("my-tool:feature")` as `isolatedBodyFeature`, check `canTransformBody(owner, method, feature)` before edits, and provide `transformedCount` for the most recent invocation. There is no global feature registration. Custom features use the same original-name rules, rollback and method reports as built-in features. API rules accept `ProtectionRule(pattern, mapOf(feature to false))`; Gradle accepts `rules { method("com/example/.*") { feature("my-tool:feature", false) } }`; CLI accepts `--disable-feature 'my-tool:feature=com/example/.*'` (custom CLI IDs require a colon). Built-in annotations retain their built-in properties; general body restrictions and structural budgets still apply to custom features.

The same seam carries the control-flow-shape technique families (opaque predicates, irreducible flow, exception-based flow, join-point/`Object` widening, dispatcher flattening): each is an ordinary `Transformer` gated on its own `BodyFeature`, registered through `TransformerRegistry`, and reads method structure through the public control-flow-graph API `com.peco2282.obfaryn.api.cfg.ControlFlowGraph` (`BasicBlock` / `ControlFlowEdge` / `EdgeKind`) — a read-only, deterministic, generation-side analysis helper that builds the basic-block/edge view of one `MethodNode` without modifying it (it refuses `jsr`/`ret`). An out-of-tree recipe can therefore author its own control-flow-shape pass against `obfaryn-api` alone: analyze with `ControlFlowGraph`, rewrite under its `BodyFeature`, declare `requiresFrameRecomputation` so the engine recomputes the `StackMapTable` (and rolls the class back if it cannot), exactly as the standard and paid-tier passes do. The paid-tier provider's stronger, per-build instances of these families are not part of the API; the seam and the analysis helper that make them authorable are. `ControlFlowGraph`/`BasicBlock`/`ControlFlowEdge`/`EdgeKind` join the stability-controlled `obfaryn-api` contract set below.

Recipes may call `excludeClass`, `excludeResource`, and `protectInput` on `AssemblyContext`. Exclusions hide entries from ordinary pass enumeration and preserve their names; direct dependency lookups remain available. `protectInput` rejects aliases of host artifact destinations, using the same identity checks as other inputs. An extension that writes additional files must validate those destinations itself.

Output tools register `OutputProcessor` through assembly. `beforeWrite` runs after passes, including on dry runs; `afterWrite` runs only after the JAR has been written. Hooks run in registration order. Integrity sealing is supplied by the standard recipe through this contract. Arbitrary extension code is trusted code; these contracts are not a security sandbox or filesystem lock.

In a cross-artifact assembly each artifact's pipeline is cut at its renaming pass: passes ordered before it run on original names, then the whole program is renamed once, then passes ordered after it (`after = setOf(StandardPassIds.RENAME)`) and `beforeWrite` hooks run per artifact on final names. The artifact's `ObfuscationContext` stays the same object throughout, and growth budgets keep accumulating against the original bodies. A pass that itself renames after that point only sees its own artifact, so it must not rename anything a sibling refers to.

Assembly output is staged: every JAR is written and verified to a `.obfaryn-*.staging` file beside its destination, then all destinations — the JARs, the mapping and each artifact's `transformationReport` — are replaced together (existing files are moved aside first), and `afterWrite` hooks run on the final paths. Any failure restores the previous files and removes new ones. This is best-effort: each replacement is atomic where the filesystem allows, but the set is not, and a killed process can leave `.obfaryn-*` files behind.

## External provider stability contract

An out-of-tree recipe — whether an open sample like `examples/custom-extension`, a platform package, or a separately distributed provider — is expected to build against one fixed contract set and nothing else. That set is: the provider/recipe entry points (`TransformationPackageProvider`, `TransformationPackage`, `PlatformPackages`), the assembly services (`AssemblyContext`, `OutputProcessor`), the pass surface (`Transformer`, `TransformerRegistry`, `PipelineConfigurer`, `ObfuscationContext` and its `classes`/`putClass`/`putResource`/mutation members), the protection surface (`BodyFeature`, `ProtectionRule`, `TransformationBudget`, `MethodTransformationReport`, the annotation-policy reader), the control-flow-graph analysis surface (`com.peco2282.obfaryn.api.cfg.ControlFlowGraph`, `BasicBlock`, `ControlFlowEdge`, `EdgeKind`), and the renaming surface (`RenamingTransformer`, `NameMapping`, `packageMapping`) together with the platform types. These are the stability-controlled, breaking-change-managed APIs: they live in `obfaryn-api` and follow its SemVer. A recipe that stays on this set composes with the standard recipe through the shared registry and executor regardless of how it is packaged or distributed, exactly as the API-only sample proves.

A recipe must not reach past that set into `obfaryn-core`, `obfaryn-standard` or `obfaryn-transformer` internals, which are not stability-controlled and may change without notice.

One explicit, narrow exception extends the contract set above: `obfaryn-transformer`'s `StringEncryptionTransformer` and `NumberObfuscationTransformer` take a pluggable `codec`/`strategy` constructor parameter — `StringEncryptionCodec` and `NumberObfuscationStrategy` (and `NumberObfuscationSelector`), both in `obfaryn-api`, are themselves documented as implementable by a recipe depending only on `obfaryn-api`. A recipe may construct either Transformer directly with its own codec/strategy and register it (`add`/`replace`) through `TransformerRegistry`, reusing the host's own constant-pool chunking, concurrent-safe caching, interface support and `StringConcatFactory` desugaring rather than reimplementing a whole pass. Only these two Transformers' own public constructors are covered; nothing else in `obfaryn-transformer` is.

### Injected runtime support is self-contained

A recipe that needs runtime support in the output (a loader, a decoder, an integrity or linkage helper) embeds its own self-contained classes through `context.putClass`, compiled only against the public API or the recipe's own sources, and takes responsibility for their names and exclusions. It does not depend on the `obfaryn-runtime` module or reuse its types as a shared library: that module is the optional prelink API an *application* compiles against (see [protection controls](protection.md)), not an internal toolkit for recipes, and its internals are not part of the contract set above. Keeping injected runtime classes independent of in-tree implementation modules is what lets an out-of-tree recipe evolve its own protection without tracking core/standard internals, and keeps each output archive self-contained.

### How output-verification failures are reported to extension authors

When output verification is enabled (the default), the host checks each emitted class and, on failure, throws with a message that separates two unrelated causes so an extension author does not chase the wrong one:

- **Missing dependency** — a referenced type is not on the classpath, so frame computation cannot resolve a supertype. The message says the type is *not on the classpath* and points at `--classpath` (or omitting verification). This is an environmental gap, not a defect in the emitted bytecode, and is **not** attributed to any pass.
- **Invalid bytecode** — the class genuinely fails the data-flow verifier. The message says the class *failed bytecode verification* and names the offending class.

In both cases the message then lists the **active non-standard passes** — every registered pass whose `Transformer.id` is absent from `StandardPassIds.all`, so exactly the extension, platform and custom passes. For **invalid bytecode** these are the suspects that could have produced the class. For a **missing dependency** the same list is diagnostic context only — which non-standard passes ran — not an attribution of the failure, which is environmental; no listed pass is implicated by a missing-dependency message. A pure standard-recipe run lists none. This is why a custom pass should give itself a descriptive, stable `id`: that id is what the author sees in the failure and uses to locate the pass. The `AssemblyTest` "output verification names the extension pass that emitted invalid bytecode" regression exercises this through the full engine path.

## Validation

With JDK 21:

```shell
bash gradlew test :obfaryn-cli:installDist :examples:custom-extension:jar
python3 scripts/verify-cli-distribution.py
python3 scripts/verify-custom-extension.py
```

Core tests deliberately omit standard/transformer implementations. The external-style sample tests cover custom budgets and rules, third-party renaming and lifecycle hooks. TestKit exercises Kotlin and Groovy provider selection. The distribution script runs a Java 8 fixture using the installed CLI plus an explicitly loaded API-only extension, then executes only the output JAR with `-Xverify:all`. These are JVM checks, not live Paper validation or proof of universal platform compatibility.
