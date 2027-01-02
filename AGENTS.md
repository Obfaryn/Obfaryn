# Repository Guidelines

Use this file as a contributor checklist. For product usage, start with
[`README.md`](README.md); for extension architecture, see
[`docs/assembly.md`](docs/assembly.md). The invariants below take precedence over
convenience when changing transformation behavior.

## Project Structure & Module Organization

Obfaryn is an ASM-based obfuscator for Kotlin/JVM and Java JARs. Gradle modules separate responsibilities:

- `obfaryn-api`: platform and transformer interfaces.
- `obfaryn-annotations`: transformation policy annotations.
- `obfaryn-runtime`: optional Java 8 prelink API and dependency-free linkage templates embedded in output JARs.
- `obfaryn-core`: standard-free archive engine, assembly, policy, budgets and reporting.
- `obfaryn-standard`: standard recipe, configured Obfuscator facade, renaming, VM and integrity tools.
- `obfaryn-transformer`: optional standard transformations and builders.
- `examples/custom-extension`: API-only external-style recipe and platform example.
- `obfaryn-cli`: Picocli command-line application.
- `obfaryn-gradle-plugin`: Gradle integration.
- `platforms/paper`: Paper platform provider and cache support.

Sources follow `src/main/kotlin` and, where needed, `src/main/java`. Tests live in `src/test/kotlin`; service registrations and fixtures use `src/main/resources` or `src/test/resources`. Shared dependency versions live in `gradle/libs.versions.toml`.

Feature policy, budgets and method reports live in `obfaryn-api/.../protection` and `obfaryn-core/.../protection`. Integer arithmetic and linkage generation live in `obfaryn-transformer/.../arithmetic` and `.../linkage`. Keep Paper-specific behavior in `platforms/paper`; consumer projects are validation inputs, not special cases in core.

## Build, Test, and Development Commands

Use JDK 21 and the checked-in Gradle wrapper (`gradlew.bat` on Windows).

- `./gradlew build`: compile, test, and assemble the project.
- `./gradlew test`: run the test suites.
- `./gradlew :obfaryn-core:test`: run engine tests without standard implementations.
- `./gradlew :obfaryn-standard:test`: run standard transformation and facade regressions.
- `./gradlew :obfaryn-gradle-plugin:test`: run Gradle integration tests.
- `./gradlew :obfaryn-cli:run --args='--help'`: run the CLI locally.
- `./gradlew :obfaryn-cli:installDist`: generate the runnable distribution under `obfaryn-cli/build/install/obfaryn`.
- `python3 scripts/verify-cli-distribution.py`: after `installDist`, transform and execute a Java 8 fixture using only the installed CLI and output JAR.
- `python3 scripts/verify-custom-extension.py`: after `installDist` and `:examples:custom-extension:jar`, load an API-only provider with the installed CLI and verify the output JAR independently.
- `python3 scripts/verify-apply-mapping.py`: after `installDist`, obfuscate a Java 8 API alone, then obfuscate a consumer with `--apply-mapping`, and run both output JARs together with the originals off the classpath; also checks merged output, provenance and stale-mapping rejection.
- `python3 scripts/verify-springboot-extension.py`: after `installDist` and `:platforms:springboot:jar`, load the self-contained Spring Boot provider with the installed CLI, verify its VM exclusions, and execute the output JAR.
- `python3 scripts/verify-springboot-runtime.py`: networked compatibility check that builds a pinned real Spring Boot application, then runs both the original and strongly transformed plain JAR against the same external dependencies. Resolves the fixture's dependencies into the isolated Gradle user home (`build/compat-gradle-home`; override with `$OBFARYN_COMPAT_GRADLE_HOME`) so it never writes into `~/.gradle`.
- `python3 scripts/verify-ktor-runtime.py`: networked compatibility check that builds a pinned real Ktor/Netty HTTP server (coroutine handlers, routing, `kotlinx.serialization` content negotiation), records the original server's HTTP responses, then starts each transformed plain application JAR against the same external dependencies and requires byte-identical responses. Covers the OSS strong recipe and, when a Pro extension JAR is present, the Pro provider in both `encrypt-classes` modes (`--condition` selects a subset; `--pro-extension` names the provider). Resolves library dependencies into an **isolated Gradle user home** (default `build/compat-gradle-home`, gitignored; override with `--gradle-user-home` or `$OBFARYN_COMPAT_GRADLE_HOME`) so it never writes into `~/.gradle`. The transformed `@Serializable` models are kept (`--keep`), which this check documents as the required remedy for the reflective serializer path.
- `python3 scripts/verify-springboot-web-runtime.py`: networked compatibility check that builds a pinned Spring Boot **web** (MVC REST) application — embedded Tomcat, `@RestController` request mapping, path and body parameters, Jackson HTTP conversion — records the original server's HTTP responses, then runs each transformed plain application JAR against the same external dependencies and requires byte-identical responses. Complements `verify-springboot-runtime.py` (which is `WebApplicationType.NONE`). Uses the isolated Gradle user home like `verify-ktor-runtime.py`. Keeps the DTOs and passes `--keep-method-parameters` (the remedy for Spring MVC binding-name inference). Default conditions are `oss-strong` and `pro-plain`; `pro-encrypt` is excluded because `pro:encrypt-classes=true` hides classes from Spring's classpath component scan (use `encrypt-classes=false` for component-scanned frameworks).
- `python3 scripts/verify-jackson-polymorphic.py`: networked compatibility check that builds a Jackson polymorphic round-trip program — `@JsonTypeInfo(use = Id.NAME)` + `@JsonSubTypes` over a sealed-style hierarchy, `@JsonProperty` wire keys, and a Java record — and requires each transformed plain application JAR to print the same marker as the original. A plain executable (no classpath scanning), so all three conditions including `pro-encrypt` apply. Confirms the `Id.NAME` type-id pattern survives renaming of the subtype classes; documents that `Id.CLASS`/`Id.MINIMAL_CLASS` would not. Uses the isolated Gradle user home.
- `python3 scripts/verify-jpa-hibernate-runtime.py`: networked compatibility check that boots Hibernate ORM against an in-memory H2 database (schema generation from an `@Entity`, persist, find-by-id, a JPQL entity+property query) and requires each transformed plain application JAR to reproduce the original output. A plain executable (entities registered via `addAnnotatedClass`, not classpath scanning), so all three conditions including `pro-encrypt` apply. Keeps the entity package; documents that JPQL/HQL string queries resolve only when the named entity and property names are kept. Uses the isolated Gradle user home.
- `python3 scripts/verify-kotlin-coroutines.py`: networked compatibility check that builds a standalone Kotlin coroutines/Flow program (suspend state machines, Flow operators, async/await structured concurrency, channels) and requires each transformed plain application JAR to reproduce the original aggregate. Carries no reflection and keeps only the entry point, so it stresses the obfuscator's handling of the Kotlin compiler's synthetic continuation/state-machine classes. All three conditions including `pro-encrypt` apply. Uses the isolated Gradle user home.
- `python3 scripts/verify-protobuf-runtime.py`: networked compatibility check that compiles a `.proto` with `protoc`, builds a protobuf-java round-trip program (nested/repeated/map fields, serialize + parse) and requires each transformed plain application JAR to reproduce the original marker. Keeps the generated protobuf package (the generated descriptor/reflection machinery is renamer-fragile) while obfuscating the hand-written driver. All three conditions including `pro-encrypt` apply. `protoc` and deps resolve into the isolated Gradle user home.
- `python3 scripts/verify-grpc-runtime.py`: networked compatibility check that compiles a service `.proto` with `protoc` and the gRPC Java plugin, implements the generated service base, and makes real unary and server-streaming calls over gRPC's in-process transport (no Netty, no ports). Keeps the generated protobuf/gRPC stub package while the hand-written service implementation is obfuscated, so it confirms the renamer keeps an override of a kept supertype method aligned. All three conditions including `pro-encrypt` apply. Uses the isolated Gradle user home.
- `python3 scripts/verify-bytecode-shapes.py`: dependency-free (javac only, no Gradle, no network) control-flow correctness stressor. Compiles one class packing awkward bytecode shapes — default-only and dense and string switches, synchronized blocks, try/catch/finally, try-with-resources, labeled break/continue, do-while, ternary chains — and requires each transformed JAR to reproduce the original aggregate under several configs including the aggressive `dispatch` (flattening) path and, when present, the Pro provider. Fast, self-contained regression coverage for the control-flow and exception-handling passes.
- `python3 scripts/verify-paper-live.py --accept-eula`: networked live-server check. After `installDist` and `:platforms:paper:jar`, downloads a Paper server (SHA-256 verified), loads each probe plugin under `platform-tests/paper-live` (`plugin/`: classic `plugin.yml`; `paper-plugin/`: `paper-plugin.yml` with a bootstrapper registering a Brigadier command) both unobfuscated and strongly obfuscated, and requires identical `OBFPROBE` markers (renamed listener receiving a real `ServerLoadEvent`, scheduler task, console command, bundled config, string/number results) with no error lines. `--probe` selects one. `--accept-eula` is the caller's acceptance of the Mojang EULA; never pass it on someone else's behalf. `--paper-version`, `--java` (JDK 21+) and `--cache-dir` override the defaults. It covers only that probe on the tested Paper/JVM, not other plugins, versions or players.
- `python3 scripts/verify-published-artifacts.py`: networked post-release smoke test. A throwaway Gradle project resolves the published Maven coordinates (default `releaseVersion`, including `obfaryn-transformer` as a consumer such as Obfaryn-Pro needs them) from Maven Central and loads them, catching a tagged release whose artifacts are not resolvable yet. `--version` and repeatable `--repo URL` (tried before Central) override the defaults.
- `python3 scripts/verify-api-compatibility.py`: networked SPI compatibility gate. Downloads the baseline (default: latest `v*` tag) of each extension-contract module (`obfaryn-api`, `obfaryn-annotations`, `obfaryn-transformer`) from Maven Central, builds the working tree's jar of each, and runs `obfaryn abi-diff` between them; a removed/renamed/visibility-reduced/descriptor-changed public member fails the check so an SPI break reaches no release. `--baseline X.Y.Z`, repeatable `--repo URL` (tried before Central) and `--json` override the defaults. Run it before bumping the version.
- `python3 scripts/compatibility/run.py`: build pinned JOML/colormath/kotlinpoet sources and run their tests against transformed JARs. Use `--project joml`, `--project colormath` or `--project kotlinpoet` to narrow the run; `--skip-build` requires an existing matching upstream build.
- API docs translations: any KDoc/Javadoc change alters the Dokka output under `docs/i18n/ja`. The `Publish API docs` job now auto-resyncs `catalog.json` on `main` (regenerating it from the build's Dokka output and committing it back with `[skip ci]`), and `validate-translations` no longer fails on a now-unused (stale) translation. So a KDoc change no longer breaks the build on its own: a reworded or removed fragment leaves its old Japanese entry behind as `stale`, and a new fragment falls back to English until translated. To localize the new text, run `./gradlew dokkaGeneratePublicationHtml`, then `scripts/docs-i18n/docs_i18n.py sync`, add/replace the Japanese entry in `translations.json`, and confirm `validate-translations`, `build` and `verify` pass (see [`docs/i18n/README.md`](docs/i18n/README.md)). Prune long-stale entries from `translations.json` when convenient; `status` lists them.
- `python3 scripts/performance/run.py`: synthetic workload, three JVM forks by default, timed warmup, latency percentiles, allocations and result checks. Run separately from builds/tests for useful timing.

Preserve Java 8 bytecode compatibility for library and CLI modules; the Gradle plugin targets Java 17.

## Coding Style & Naming Conventions

Follow `.editorconfig`: UTF-8, LF endings, final newlines, and two-space indentation for `.kt` and `.kts` files. Batch scripts use CRLF. Use `UpperCamelCase` for types, `lowerCamelCase` for functions and properties, and packages under `com.peco2282.obfaryn`. Match surrounding code; no dedicated formatter or lint task is configured.

When you add a new public API member to a contract module (`obfaryn-api`, `obfaryn-annotations`, `obfaryn-transformer`, `obfaryn-bytecode` — the frozen "External provider stability contract" in [`docs/assembly.md`](docs/assembly.md)), give it a KDoc `@since <version>` tag naming the release it first ships in (the upcoming `gradle.properties` `releaseVersion`). Tag the source declaration (class, function, property); a `@JvmOverloads`/defaulted-parameter overload that appears in a later release gets its own `@since` note. Existing members are not all tagged — `@since` was backfilled only where the introducing release was determinable from `obfaryn abi-diff` between published tags, so a missing `@since` does not mean "since 1.0.0"; do not guess one retroactively.

## Testing Guidelines

Use JUnit Jupiter; plugin integration tests also use Gradle TestKit. Name test classes/files `*Test` and use descriptive test methods. Add regression tests for transformation changes, checking both bytecode validity and runtime behavior where relevant. Use temporary directories for generated JARs. No numeric coverage threshold is configured.

For Gradle DSL changes, exercise Kotlin and Groovy through TestKit; nested rule objects use Gradle's `ObjectFactory` so Groovy closures configure the intended target. For CLI changes, cover both default and `obfuscate` invocations. Validate processed JARs with JVM verification and remapped consumer tests, excluding original application classes/JARs from the runtime classpath. Previously passing artifacts do not validate changed code.

## Transformation and Configuration Invariants

- Keep core free of standard/transformer dependencies. Public assembly contracts belong in API; external recipes and platform packages use the same registry and executor. See `docs/assembly.md`.

- VM selection stays annotation/explicit-pattern driven. Never infer execution frequency from names such as `tick` or `onTick`, and never expand VM selection through a protection profile.
- Explicit `controlFlowMode` overrides legacy flow flags and the `strong` default. `NONE` disables registration of that pass; a per-method permission cannot enable a globally absent pass.
- Resolve feature rules using original method identities. Existing body restrictions take priority, followed by method annotations, class annotations, matching rules and run defaults. Later matching rules override individual properties.
- Keep Gradle nested options and their flat aliases backed by the same values. Document any explicit-mode precedence separately. `transformers { ... }` creates a list; register passes through `pipeline` or supply that list to the host.
- Budgeted body passes commit per class and pass. Roll back fields, initializers and helper injections together. Respect cumulative growth, generated method code limits and class-file limits; oversize comparison must not prevent rollback.
- Report methods in injected helper classes too. Rejected new methods have zero committed output size. Global passes, including the fallback prelink API injection, have separate semantics from class-local body budgets.
- Prelink is explicit and bounded by site count, not elapsed time. It does not execute targets but can initialize the caller; do not add automatic lifecycle scans or claim to eliminate JVM linkage/JIT costs.
- Validate artifact destinations before writing. Share `core.io.ArtifactPaths` identity checks across core and CLI; cover hard links, symbolic links, future destinations and `..` after links. Do not overwrite inputs, dependencies, integrity keys or another artifact. These checks are not filesystem locking or a multi-artifact transaction.

## Implementation Status and Validation Scope

See [protection controls](docs/protection.md) ([日本語](docs/protection.ja.md)) and [assembly contracts](docs/assembly.md) ([日本語](docs/assembly.ja.md)). The six originally requested features are implemented; do not treat historical handoff failures as current TODOs without reproducing them against current artifacts.

Separate implementation work from remaining release/runtime validation. Local JDK 21 tests, classpath JAR checks, TestKit, public-project tests and synthetic measurements do not establish live Paper behavior beyond the narrow `verify-paper-live.py` probe (no player, one plugin, the versions actually run), all supported JVM/OS combinations or remote CI success. `module-info`'s `exports`/`opens`/concealed-package entries are rewritten under `--flatten-packages` (see `RenamingTransformer.packageMapping`); `requires` directives and the module's own declared name are intentionally never rewritten, and a minimal named-module case now runs the obfuscated module on the module path as a repeatable regression (`ModulePathExecutionTest`, which loads a `uses`/`provides` service provider through the rewritten descriptor); broader module-path scenarios remain outside the suite. Do not claim unchanged performance, universal compatibility or commercial readiness from these checks. Repeat relevant validation after code changes; avoid rerunning unchanged expensive checks without a reason.

## Commit & Pull Request Guidelines

Recent commits use descriptive imperative subjects such as `Add ...`, `Remove ...`, and `Refactor: ...`. Keep commits focused. In pull requests, explain the behavior change, affected modules, and validation commands/results; link related issues when applicable. Update both `README.md` and `README.ja.md` for documented user-facing changes.

In commit messages and PR/issue text, wrap Javadoc/KDoc tags and any other `@name` token in backticks — write `` `@since` ``, `` `@Virtualize` ``, `` `@HotPath` ``, not a bare `@since`. GitHub renders a bare `@word` as a mention of the user with that handle (so `@since` links to an unrelated account and shows its display casing), which is never intended here.

Include reusable verification scripts and durable developer/user documentation. Leave local handoffs such as `NEXT_SESSION_PROMPT.md`, dated one-off validation notes, build outputs, mappings, detailed reports and temporary logs out of commits unless explicitly requested. Preserve those local files instead of deleting them.
