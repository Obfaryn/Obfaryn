# Feature policy, structural budgets and explicit prelinking

These features apply to JVM programs independently of Paper. Method identities use original JVM internal names: `com/example/Physics.step(I)I`. Application roots are required for call indirection and integer arithmetic. Existing `@Virtualize` selection, exclusions and its analysis report remain separate; ordinary body budgets do not predict or bound interpreter execution time.

The controls are independent:

| Control | Purpose |
| --- | --- |
| Feature policy | Decide which transformations may affect each original method |
| Structural budgets | Bound code growth and roll back an over-budget class/pass atomically |
| Explicit prelinking | Prepare a bounded set of call sites without executing their targets |

Configuration is resolved from original method identities. Body restrictions win first; annotations and matching rules then refine individual features. A per-method permission cannot enable a pass that is globally absent.

## Per-feature annotations

```kotlin
import com.peco2282.obfaryn.annotations.*

@Protection(
  controlFlow = FlowProtection.LIGHT,
  callIndirection = ProtectionMode.DISABLED,
  integerArithmetic = ProtectionMode.DISABLED,
)
class Physics {
  @Protection(stringEncryption = ProtectionMode.ENABLED)
  @PerformanceBudget(maxAddedInstructions = 64, maxGrowthPercent = 175)
  fun step(n: Int): Int = n + 17
}
```

`Protection` has independent `stringEncryption`, `numberObfuscation`, `callIndirection`, `integerArithmetic` and `constantFields` permissions (`INHERIT`, `ENABLED`, `DISABLED`). `controlFlow` is `INHERIT`, `NONE`, `LIGHT` or `DISPATCH`. A class supplies defaults; a method overrides individual properties. `ENABLED` permits an already enabled pass; it does not register a globally disabled pass. A method's `constantFields` setting is meaningful on a class initializer, rather than on arbitrary methods.

Precedence, from strongest to weakest:

1. Class exclusions and existing `NoObfuscation`, `RenameOnly`, `HotPath` body policy.
2. Explicit method `Protection` properties.
3. Explicit class `Protection` properties.
4. Matching API rules (last matching rule wins per feature).
5. Run defaults.

Existing method-level `@Virtualize` behavior under class-level `@HotPath`/`@RenameOnly` remains as before. A new `Protection` annotation cannot bypass those restrictions. `@NoVirtualize` opts a declaration out of virtualization only, leaving the other body passes in effect; a method annotation overrides the class decision in either direction, and `@Virtualize` with `@NoVirtualize` on one declaration fails validation. `KeepName` only preserves names. No arbitrary names such as `tick` or `onTick` influence core policy.

A repeated stack of these annotations can be bundled behind one of your own. Mark an `annotation class` with `@ObfuscationBundle` alongside the policy annotations it stands for; before policy resolution each class, method or field using that annotation is resolved as if the bundle's carried annotations were written there directly. Expansion is opt-in (only `@ObfuscationBundle`-marked declarations expand), resolves the declaration from the input or the configured classpath (unresolved is left as-is), carries fixed argument values, recurses into nested bundles with a cycle guard, and lets an annotation written directly on the declaration win over the same one a bundle contributes. A self-conflicting bundle fails validation with a message naming it. A bundle only composes annotations a pass already understands; it creates no new transformation. A composite is an ordinary user annotation and rides through to the output by default; declare `@ObfuscationBundle(strip = true)` to also remove, from the output, that bundle's own usage and the annotations it contributed to each node (after expansion and resolution read them), leaving annotations written directly on a node untouched. Removal is by descriptor and output-wide; Obfaryn's own carried annotations follow the default strip policy, while a non-Obfaryn type a stripping bundle carries is removed wherever it appears unless an explicit `keepAnnotations` entry keeps it.

These annotations are build-time only (`BINARY`-retained, invisible to runtime reflection), so they are **stripped from the output by default** — otherwise `javap`/decompilers could read which methods carried `@Protection(STRONG)`/`@Virtualize`. Removal is the final step before writing, after every pass and policy query has read them, and changes no stack/frame. Tune it with `keepObfuscationAnnotations` (keep the whole `com.peco2282.obfaryn.annotations.*` group), `keepAnnotations` (keep named types; overrides every strip source) and `stripAnnotations` (remove extra types); listing one type in both keep and strip is rejected. CLI: `--keep-obfuscation-annotations`, `--keep-annotation`, `--strip-annotation`.

For source-independent configuration:

```kotlin
import com.peco2282.obfaryn.api.protection.*

val rules = listOf(ProtectionRule(
  methodPattern = "com/example/Physics\\.step\\(I\\)I",
  features = mapOf(BodyFeature.CALLS to false),
  controlFlow = ControlFlowMode.LIGHT,
  budget = TransformationBudget(maxAddedInstructions = 64),
))
```

Rules match ORIGINAL identities even after renaming/relocation. A rule budget replaces the run budget; class/method budget annotations then inherit or override its individual properties. Annotation values of `-1` inherit. Other negative values fail before output.

## Gradle and CLI configuration

Gradle Kotlin and Groovy builds can group settings by feature:

```kotlin
obfaryn {
  applicationPackages += "com.example"
  protection = "strong"
  controlFlow { mode = "light" }
  calls { enabled = true; prelink = true }
  arithmetic { enabled = true; maxOperationsPerMethod = 4 }
  reports {
    methods = "build/methods.json"
    virtualization = "build/virtualization.json"
  }
  rules {
    method("com/example/Physics\\.step\\(I\\)I") {
      calls = false
      integerArithmetic = false
      controlFlow = "none"
      performance { maxAddedInstructions = 64 }
    }
  }
}
```

`controlFlow.mode` accepts `inherit`, `none`, `light` or `dispatch`, ignoring case.
An explicit mode overrides the legacy control-flow flags and `protection = "strong"`.
`none` disables the entire control-flow pass, including per-method requests. `inherit`
uses the existing flags and protection level. The mode never selects virtualization.
Other nested properties share their values with the existing flat settings, so the last
assignment wins. `calls.prelink = true` requires `calls.enabled = true`.

Rule properties `strings`, `numbers`, `calls`, `integerArithmetic` and `constantFields`
are nullable booleans: omitted/null inherits. `controlFlow` uses the modes above.
Rules retain declaration order and the policy precedence described earlier. A rule's
`performance` block replaces the run budget; unspecified limits in that block use
`TransformationBudget` defaults, rather than inheriting run limits. Existing
`protectionRules` API values and this DSL share one rule list.

Report paths and additional Gradle `classpath` entries resolve relative to the project.
`reports.methods` aliases `transformationReport`; `reports.virtualization` aliases
`virtualize { report = ... }` and does not select or analyze methods by itself.
The strong profile still supplies its default virtualization report when no path is set.

CLI example (quote regexes so the shell does not interpret them):

```sh
obfaryn app.jar --platform generic --application-package com.example \
  --protection strong --control-flow-mode light \
  --call-indirection --prelink-calls --integer-arithmetic --arithmetic-operations 4 \
  --disable-feature 'calls=com/example/Physics\.step\(I\)I' \
  --disable-feature 'integer-arithmetic=com/example/Physics\.step\(I\)I' \
  --max-added-instructions 256 --transformation-report methods.json
```

`--disable-feature FEATURE=REGEX` is repeatable and creates ordinary feature-policy
rules using original method identities. Features are `strings`, `numbers`, `control-flow`,
`calls`, `integer-arithmetic` and `constant-fields`. Only the first `=` separates the
feature and regex; a regex may contain `=`. Existing annotations retain their higher
priority. To disable the whole control-flow pass even under `strong`, use
`--control-flow-mode none`. Explicit mode selection takes precedence over
`--control-flow` and `--lightweight-control-flow`, regardless of argument order.
`--no-rename-classes`, `--no-rename-methods` and `--no-rename-fields` control renaming
independently; `--no-rename` disables all three.

For repeatable invocations, put one argument per line in an `@args.txt` file, quoting
arguments that contain spaces. Use JVM internal names (`/`) in method regexes and
package names (`.`) in application roots. Structural limits are counts, not time limits.

## Feature-off byte identity

Selecting no feature changes nothing. When a transformation feature is not enabled — whether a
built-in control (feature policy leaves it off, `controlFlowMode = NONE`, an arithmetic/call feature
disabled) or an out-of-tree recipe's `BodyFeature` that no rule or default turns on — the pass is not
registered, runs no rewrite, and the emitted bytecode is **byte-for-byte identical** to a build
without that feature. A pass registered but matching no method likewise emits its inputs unchanged.
This holds for custom features too: they follow the same original-name rules, rollback and reporting
as built-in ones, and an unselected custom `BodyFeature` is as absent from the output as an unselected
built-in one.

This is a load-bearing invariant, not a convenience. Every A/B comparison in the project depends on
it: the strength-evaluation controls (`oss-strong` and the single-pass diagnostics) and the
decompiler-resilience harness measure a feature by diffing its output against the same build with the
feature off, so an off feature that perturbed even one byte would corrupt every such baseline.
Equally, a transformation that cannot produce verifiable bytecode (frame recomputation fails) is
discarded and the class restored to its pre-pass bytes (see [Structural budgets](#structural-budgets)),
so a declined transformation is indistinguishable from the feature being off. Regression coverage
exercises the off path as its own case; a feature whose off build is not byte-identical is a bug.

## Structural budgets

```kotlin
obfaryn {
  applicationPackages += "com.example"
  protection = "strong"
  controlFlow { mode = "light" }
  calls { enabled = true; prelink = true }
  arithmetic { enabled = true; maxOperationsPerMethod = 4 }
  reports { methods = "build/protection-decisions.json" }
  performance {
    maxInputInstructions = 2000
    maxInputBranches = 128
    maxAddedInstructions = 256
    maxGrowthPercent = 175
    growthAllowanceInstructions = 64
    maxOutputCodeBytes = 60000
  }
}
```

The core API exposes `transformationBudget`, `protectionRules`, `integerArithmetic`, `maxArithmeticOperationsPerMethod`, `prelinkCalls` and `transformationReport` on `ObfuscationConfig`. `TransformationBudget.latencySensitive()` supplies the limits above. It is a starting point for measurement, not a latency guarantee.

- Input instruction and branch-instruction limits are checked before each pass. A switch counts as one branch instruction.
- Added instructions and percentage growth are cumulative against the original method body, across ordinary passes. `maxAddedInstructions = 0` is valid and permits no added instructions.
- The percentage check allows `outputInstructions <= max(originalInstructions * maxGrowthPercent / 100, originalInstructions + growthAllowanceInstructions)`. The allowance defaults to 64 instructions so small Kotlin lambdas and compiler-generated methods can still receive encryption. It is cumulative, never resets per pass, and is used only when `maxGrowthPercent` is set. No lambda detection or naming heuristics are used. Added-instruction, output-code and class-file limits still apply independently.
- Set `growthAllowanceInstructions = 0` for the previous strict ratio. For example, a four-instruction body at 175% permits 68 output instructions by default, or seven with allowance zero. The option also works in rule-level `performance` blocks and `@PerformanceBudget(growthAllowanceInstructions = ...)`; annotation `-1` inherits while `0` explicitly selects a strict ratio.
- Output code size uses ASM's conservative maximum encoded size, including possible branch widening. It may reject a method whose actual encoding would be smaller.
- Generated synthetic helpers, including methods in separately injected helper classes, are checked against their resolved output code limits but do not have a meaningful original-body growth ratio. A helper class uses its own feature-policy identity and annotations with the run budget as its default. New initializers also respect the added-instruction limit.
- The engine always checks class-file code/constant-pool limits for participating passes. Optional structural limits default to unlimited; the class-file limit remains mandatory.

Candidates commit **per class and pass**. If one changed method exceeds an output budget, that entire class's changes for that pass are rejected, including generated fields, initializers and helper classes. Changes committed by previous passes remain. This deliberately conservative behavior prevents partially extracted constants or decoders with missing cache initialization. It can leave more code readable than a method-only rollback would.

String/number transformations, constant extraction, control flow, integer arithmetic and call indirection use this isolation. Global transformations such as renaming and virtualization have their own semantics. The global fallback that ensures the optional `ProtectionRuntime` API is available also remains outside class-local body budgets. Custom passes may opt in with `Transformer.isolatedBodyFeature`; the contract permits one candidate class, dependency lookup for reading and buffered class injection, but prohibits resource mutation, dependency mutation and class removal. `skipReason` supplies a pure, randomness-free diagnostic. `transformers { integerArithmetic(...); callIndirection(...) }` builds a list; register or supply that list explicitly as described in the main README.

**Fixed:** through the standard `Obfuscator`/`StandardPackage` facade, virtualizing a method whose body references a class outside the input JAR's own classes (practically any JDK API call — `Integer.valueOf`, an array type, an exception type, …) used to fail obfuscation outright with an opaque `NoSuchMethodError`/`NoSuchFileException` from `BridgeRegistry`. The classpath list `BridgeRegistry` uses to resolve such a class was built as `context.classpath + context.input`; since `java.nio.file.Path` implements `Iterable<Path>`, Kotlin resolved that `+` to the `Iterable` overload and silently exploded the single input-JAR path into its filesystem segments (`/tmp/x/in.jar` → `["tmp", "x", "in.jar"]`) instead of appending it whole, so every lookup through that path failed before ever reaching the classloader fallback. Fixed in `StandardPackage` by forcing the single-element list overload (`context.classpath + listOf(context.input)`). The existing `Virtual*Test` unit tests never caught this because they either construct `VirtualizationTransformer` directly with their own `classpath` (bypassing `StandardPackage` entirely) or use `virtualizationAnalyzeOnly`, which returns before the transformer runs; [`VirtualizationExternalClasspathTest`](../obfaryn-standard/src/test/kotlin/com/peco2282/obfaryn/core/VirtualizationExternalClasspathTest.kt) now exercises the full facade with a method that calls into the JDK standard library, as a real `--virtualize-method` user would.

## Integer expressions

`integerArithmetic = true` / `--integer-arithmetic` rewrites bounded int/long addition, subtraction and XOR with keyed modular identities, and diversifies the shift count of the six shift operators (`<<`, `>>`, `>>>` on int and long) by adding a multiple of the JVM shift-mask width (32 for int shifts, 64 for long shifts), which the shift masks away (`count & 0x1f` / `count & 0x3f`) so the result is unchanged. It preserves JVM overflow, the masked shift result, left-to-right operand evaluation and side effects, and never duplicates an operand. It does not rewrite floating-point expressions, multiplication, division or remainder. Constructors, initializers and synthetic methods are excluded. There is no interpreter, boxing or added method invocation in the generated expression. Extra instructions can still affect execution and JIT decisions; the JIT may simplify them and an analyst can recover the identity.

## Explicit call preparation

Enable `prelinkCalls = true` / `--prelink-calls` together with call indirection. Applications that call the optional API can compile against the small, zero-dependency Java 8 module:

```kotlin
dependencies {
  compileOnly("com.peco2282.obfaryn:obfaryn-runtime:<your-version>")
}
```

The obfuscator embeds the API when enabled; the engine is not a runtime dependency. Generated helpers use `ClassValue` to avoid retaining child-loader caller classes in a parent-held global map.

```kotlin
import com.peco2282.obfaryn.runtime.ProtectionRuntime

// At an explicitly chosen startup point, outside latency-sensitive work:
var offset = 0
while (true) {
  val prepared = ProtectionRuntime.prelink(Physics::class.java, offset, 32)
  if (prepared == 0) break
  offset += prepared
}
```

`prelink(caller, startSite, maxSites)` returns the number of sites processed in that stable range. `prelink(caller, maxSites)` starts at zero. Repeated calls are safe but do not advance an implicit cursor. Arguments must be non-negative. A class without a generated entry returns zero.

Prelink targets the built-in call-indirection scheme only (`prelinkCalls` requires `callIndirection`). The generated preparation entry and the `ProtectionRuntime` API are a matched pair: a program that calls `ProtectionRuntime.prelink` takes a compile-time dependency on `obfaryn-runtime` even though the engine embeds the API into the output. A recipe that replaces how call sites are linked — rather than extending Obfaryn's built-in indirection — cannot be combined with this prelink; such a recipe supplies its own preparation (or none) in place of it.

This API **does not invoke call targets**. It loads their classes without initialization, resolves handles using the original caller's lookup, and caches constant call sites. Invoking the generated entry **does initialize the selected caller**; choose its lifecycle point explicitly. Resolution may fail if a dependency, member or access permission is unavailable, even for a path the application would not yet execute. Failures propagate; no silent success is reported. One resolved site can load dependencies and take substantial time: a site-count limit is not a time limit.

Preparation reduces decoding/lookup work in the first real invocation. The JVM still performs the actual `invokedynamic` linkage on first use and may compile code later. It does not guarantee zero first-use latency. Generated entries are chunked to avoid one oversized preparation method. Nothing automatically scans or initializes classes, and no Paper lifecycle method is intercepted.

## Decision reports

`--transformation-report PATH` writes schema version 2 JSON. `ObfuscationResult.transformerReports[*].methods` exposes the same method rows. Only executed passes appear; detailed rows cover the class-local ordinary body passes.

Each row contains original identity, `applied` / `skipped` / `rejected`, a reason, input/output executable instruction and branch-instruction counts, and conservative input/output code bytes. Reasons distinguish legacy annotations, individual feature restrictions, input limits, class rollback, unsupported shapes and generated helpers. Excluded classes are included as skipped rows. Methods in separately injected helper classes are included with reason `generated-helper-class`. Rejected helper rows have zero input and output size because those helpers are not committed. The report is optional and contains original names: do not distribute it with the protected JAR.

Schema version 2 adds two fields to each row. `growthPercent` is `outputInstructions * 100 / inputInstructions`, or `-1` when there is no input body to grow from (a generated helper or initializer). `appliedConstraints` is the structural budget actually in effect for that method — `maxInputInstructions`, `maxInputBranches`, `maxAddedInstructions`, `maxGrowthPercent`, `growthAllowanceInstructions` and `maxOutputCodeBytes`, with `null` for an unset optional limit — or `null` for a pass that is not body-budgeted. Version 2 is a backward-compatible addition: every version 1 field keeps its name and meaning, so a consumer reading only those fields is unaffected. A report consumer can use `growthPercent` and `appliedConstraints` together with the rejection reason to quantify how close each method ran to its limits without reconstructing the budget resolution.

Besides the per-method rows, each executed pass carries a `metrics` map. For the virtualization pass this includes `selectorMatched` (how many methods the `--virtualize-method` selectors matched, before eligibility) and `selectorEligible` (how many of those were actually virtualizable), present only when the match count is non-zero. These let a build confirm a selector reached the intended methods — "selector matched N, M eligible" — without the noise of a build-log line; the zero-match case is already surfaced as a warning.

Before reading or transforming the input, core checks JAR, mapping (including its default destination), method report and virtualization report destinations against one another and against inputs, dependencies and integrity keys. CLI summary reports use the same file-identity check. Existing hard links and symbolic links, including aliases of future destinations, cannot bypass this check. A collision fails before any output is written. These checks do not make the separate artifact writes one transaction.

CLI counterparts: `--max-input-instructions`, `--max-input-branches`, `--max-added-instructions`, `--max-growth-percent`, `--growth-allowance-instructions`, `--max-output-code-bytes`, `--arithmetic-operations`.

`scripts/report-summary.py` aggregates a schema version 2 transformation report into a protection-application summary: per-pass applied/skipped/rejected counts, rejection/applied-reason histograms (including a `generatedHelpers` count — how many rows are a newly injected method or helper class, not an existing method BudgetedPass changed in place), aggregate instruction growth, and committed methods that ran within a threshold of a structural limit. `near_limit` mirrors `BudgetedPass.kt`'s own rejection rule exactly, not just `growthPercent`: the effective growth limit is `max(base * maxGrowthPercent / 100, base + growthAllowanceInstructions)`, since for a small method the allowance usually dominates and raises the true limit far above the configured percentage (omitting it over-reports "near limit" for exactly the methods it exists to protect); both that check and `maxAddedInstructions` compare against each method's *cumulative* pre-pipeline size, tracked across every pass in the report, not its size entering the one pass being summarized. It optionally folds in the `--report` summary JSON (top-line protection counts) and input/output JAR sizes, and can emit a machine-readable `--json` summary and a self-contained `--html` report. It measures protection *application*, which is not the same as analysis difficulty: a committed method is not proven hard to reverse, and a skipped method may be an intentional keep/exclusion. Because the input report carries original names, keep it and any derived summary out of distributed artifacts. `--self-test` runs built-in checks, including boundary cases for the `near_limit` formula above, without a report.

`scripts/analyze-recoverable-structure.py` fills the residual-information gap the above does not cover: it builds a small fixture with deliberately known class/method/field names, string and numeric literals, and branch structure, obfuscates it with a representative strong profile (renaming, string encryption, number obfuscation, lightweight control flow, call indirection, and one explicitly virtualized method), and compares both JARs' class files directly with the JDK's own `javap` — not a specific third-party decompiler — to report which original names, string literals and numeric literals are still present verbatim in the output, and bytecode-level indicators (branch count, `invokedynamic` call sites, the virtualization interpreter's dispatch shape) that remain visible. `javap` disassembles any valid bytecode unconditionally, so a method it prints in full is not evidence of weak protection, and a method a *specific* decompiler renders badly is not by itself evidence of strong protection; this script's numbers are decompiler-independent for exactly that reason, and are an inventory of recoverable structure, not an analysis-difficulty or security-strength score. A second section runs the actual CFR decompiler (downloaded from Maven Central and checksum-verified, cached after the first run; the section is omitted, not a failure, when offline) over both JARs and checks the same literals against its reconstructed source text, plus the decompiled character-length of the two methods call indirection and virtualization touch — evidence about that one decompiler version specifically, not decompilers in general.

`scripts/residual-leak-scan.py` applies the same "present verbatim in the output" check to an *arbitrary* original/obfuscated JAR pair rather than a built-in fixture, so it can be run over your own build output. Given `--original`, `--obfuscated` and the obfuscator's `--mapping`, it reports renamed names that still appear verbatim in the output's class files (a reference the renamer did not rewrite, or a name embedded in Kotlin `@Metadata`), original `CONSTANT_String` literals that survived string encryption, and — advisory only — `CONSTANT_Integer` constants present in both. Name-leak detection is mapping-driven: it only checks names the mapping says were renamed, so a kept name is correctly not reported, and without `--mapping` the name section is skipped rather than guessed. `--fail-on-leak` makes it exit non-zero for CI gating; `--self-test` builds its own fixtures with `javac` only (no Gradle, no obfuscator) and checks that a clean pair reads clean and a leaky pair reads leaky, and is wired into CI next to `report-summary.py --self-test`. A `--release-set manifest.json` mode scans several artifacts of one release together (a JSON array, or `{"artifacts": [...]}`, of `{name?, original, obfuscated, mapping?}` with paths relative to the manifest) and classifies every name that leaks across them: a renamed name that leaks in *every* artifact that renamed it is reported as `uniform` — the renamer treated it consistently, so it reads as a deliberately kept or shared reference rather than a bug — while one rewritten cleanly in some artifacts but left behind in others is `partial`, a genuine per-artifact leak. Under `--release-set`, `--fail-on-leak` gates on a partial name leak (not on uniform ones) and on any surviving string. Like the tools above it measures what is recoverable verbatim, not analysis difficulty, and its input/output carry original names, so keep them out of distributed artifacts.

`scripts/decompiler-resilience.py` complements the `javap`/verbatim view above with a *structured-decompiler* measure: how much of a program each of CFR, Vineflower and Procyon can turn back into **recompilable Java**. Given `--original` (unobfuscated) and `--obfuscated` JARs, it decompiles both with each tool, compiles every recovered source on its own with the analysed JAR on the classpath (per file, so one class the decompiler mangled into unparseable Java cannot abort the batch and undercount the rest), and reports, per decompiler, the fraction of each JAR's own top-level classes that recompile plus the *drop* from baseline to obfuscated. The drop — not the obfuscated number alone — is the signal, because baselines are below 1.0 (Procyon in particular leaves a dirty baseline even on ordinary code). The decompiler JARs are version-pinned and checksum-verified, cached after first use, and each degrades independently (its row is reported null, not a failure, when offline or on a checksum mismatch), exactly like the CFR section above. It measures *structured* decompilers only — a bytecode-direct reader (e.g. Krakatau) is not measured and not claimed defeated — and reports evidence about those pinned versions specifically, not decompilers in general. `--include`/`--obf-include` are regexes over binary class names that scope which classes count in each JAR (the obfuscated name can differ, e.g. after `--flatten-packages`), `--json` emits the per-decompiler matrix and deltas, and `--self-test` checks the scoping, marker and recompile-counting logic offline with `javac` alone — no decompilers, no network. Like the tools above it measures what is recoverable, not analysis difficulty; feed it structured-decompiler recovery-cost evidence for [`docs/strength-evaluation.md`](strength-evaluation.md), never a standalone strength score.

`obfaryn diagnose` joins a build's mapping and transformation report (no re-run) to explain, for one original or obfuscated class/method, which reporting passes touched it, how (`applied` / `rejected` / `skipped`) and why. It then adds, per finding, the provenance of that decision (an `applied` pass is a suspect for a post-obfuscation fault; a budget-`rejected` pass had its own candidate for that class and pass discarded, so its changes are absent from the emitted method — though changes committed by earlier passes remain — and it is not the cause) and the specific lever that changes it — the pass's own `--disable-feature`/`--exclude-virtualization` option scoped to the class as an anchored regex, `--control-flow-mode none`, the relevant budget lever, or removing the annotation/feature-policy that skipped it. `--jar` verifies the mapping's provenance against the output so a mismatched build is caught, and `--json` emits machine output including a `suggestions` array. Passes that emit no per-method rows (renaming) are not listed; the member's rename is shown from the mapping. `obfaryn diagnose-set --artifact REPORT=MAPPING ... TARGET` is the N-artifact generalization: it lines up, for one original class/method, how each artifact of a release set treated it (`applied`/`rejected`/`skipped`/`absent`) and marks a pass `DIVERGENT` when the artifacts that contain the member do not all give it the same status — a member protected in one jar but not another (the per-artifact counterpart of `residual-leak-scan --release-set`'s uniform-vs-partial split). `--fail-on-divergence` exits non-zero for CI, and `--json` emits the per-artifact cells. `obfaryn abi-diff --old PREVIOUS.jar CURRENT.jar` compares the public/protected surface of two output JARs and reports members a consumer compiled against the previous JAR would lose — a rename, a dropped or hidden member, or a changed JVM descriptor — as breaking (non-zero exit for CI) and additions as compatible; `--json` emits machine output. Add `--consumer JAR` (repeatable) to carry the surface diff one hop further — the transitive impact: each consumer JAR's own references are scanned and the ones that land on a removed or descriptor-changed member (matched by the old key it was compiled against), or on a dropped class, are reported as breaking call sites with their enclosing consumer method, so "the surface changed" becomes "this downstream artifact's call to X breaks" (and a consumer that touches none of it is reported binary-compatible). `--consumer` refines the report only; the exit code still gates on the producer surface. `abi-diff` compares only the two output JARs and reports the (obfuscated) member names as they appear in them; it takes no mapping. `diagnose` is the command that reads original names from the mapping it is given, so keep *its* inputs (mapping and transformation report) out of distributed artifacts.

When `--verify-output` (or `strong`) rejects an emitted class, the failure distinguishes an unresolved type — a dependency missing from `--classpath`, surfaced during frame computation, which is an environmental gap rather than invalid output — from genuinely invalid bytecode (including, when frames are recomputed, a reference whose type the JVM verifier would reject; a method that needs an unresolvable class is not judged by that check), names the offending class, and lists the run's active non-standard (extension/platform) passes as the likely source. The multi-artifact assembly path reports the same suspect passes as the single-artifact path.

## Repeatable verification

- `./gradlew test`: feature regression suites, including modular overflow, floating-point non-interference, operand side effects, policy inheritance, original-name rules, cumulative budgets, class-atomic rollback, bounded/concurrent preparation and Kotlin-style enum array cloning.
- `python3 scripts/compatibility/run.py`: clones pinned public commits from `scripts/compatibility/corpus.json`, builds upstream sources, transforms their JVM JARs and runs the same compiled tests against the transformed artifacts. Production output directories AND the original production JAR are removed from the replacement test classpath. Public API names are kept for these library projects. JVM verification is enabled. Upstream source algorithms are not edited. `--skip-build` is for an existing matching local build; do not use it for fresh CI validation.
- `python3 scripts/performance/run.py`: synthetic entity-loop comparison, independent JVM forks, alternating run order and a minimum timed warmup before resetting inputs for the measured phase. Records cold invocation, explicit preparation cost, warm p50/p95/p99/max, thread allocations and a bit-exact checksum. It includes a `HotPath` control group. Optional `--max-p99-ratio` and `--max-extra-bytes-per-tick` fail a local regression gate. Shared-runner timing is noisy; this is not a Minecraft TPS benchmark.

The GitHub workflow runs unit/integration tests (including a small, fixed-size `FuzzDifferentialTest` run) on every push/PR; public-project builds, the synthetic/VM benchmarks, a larger (200-case) fuzz run and a JDK 8/17/21/25 execution matrix (`scripts/verify-jdk-matrix.py`) run weekly and on manual dispatch, which also accepts a `fuzz_cases` input for a deliberately much longer fuzz run. Obfaryn itself always builds with JDK 21 (see AGENTS.md); the JDK matrix validates only that a JAR it produces still runs correctly on other JDKs, not Obfaryn's own build requirements, and only the JDKs installed on the runner (JDK 11 is not currently in the matrix). Logs and JSON results are retained as artifacts, and a fuzz failure's minimized, reproducible source is uploaded too. These checks strengthen release evidence; they do not establish that every JVM framework is compatible or that commercial readiness and unchanged runtime performance are guaranteed. Actual server startup, workload tails, memory/GC and deployment combinations still require representative testing.

API default hooks use JVM defaults with Kotlin `DefaultImpls` compatibility bridges. A regression test compiles a policy implementation against the old interface shape and loads it against the current API. See the [Kotlin compiler options](https://kotlinlang.org/docs/gradle-compiler-options.html).

The prelink embedding path is validated for classpath JARs; its behavior on the module path (named modules) is not separately validated. A `module-info.class` descriptor's `exports`/`opens`/concealed-package entries are rewritten under `--flatten-packages`, consistent with where application classes actually relocate; `uses`/`provides`/main-class already follow renamed classes through the same mechanism independently of flattening. `requires` directives and the module's own declared name are never rewritten, by design: they identify other modules and this module's own identity, neither of which this engine renames. A minimal named-module case is covered by a repeatable regression that runs an obfuscated, package-flattened module on the module path and loads a `uses`/`provides` service provider through the rewritten descriptor, so the rewritten `provides`/`uses`/`exports` are exercised for consistency; broader module-path scenarios are not separately validated. See [assembly contracts](assembly.md) for the `packageMapping` contract a custom renamer can publish. Static handle lookup initialization semantics are described by [MethodHandles.Lookup](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/MethodHandles.Lookup.html#findStatic(java.lang.Class,java.lang.String,java.lang.invoke.MethodType)).

`ReflectionScanner` (`obfaryn-standard`) protects names referenced only through a constant-string reflective lookup, so a rename pass does not silently break a call it cannot see: `Class.forName`/`ClassLoader.loadClass` with a literal class name, `Class.getMethod`/`getDeclaredMethod`/`getField`/`getDeclaredField` with a literal member name and a staticially resolvable receiver type, and `MethodHandles.Lookup.findStatic`/`findVirtual`/`findSpecial`/`findGetter`/`findSetter`/`findStaticGetter`/`findStaticSetter`/`findVarHandle`/`findStaticVarHandle` with a literal `(Class refc, String name, ...)` pair. `findConstructor(Class refc, MethodType type)` has no name argument; it is matched by its literal receiver class alone, keeping that class's constructor(s). Each match keeps the exact class/member it can resolve; `findVirtual`/`findGetter`/`findSetter` also keep the same-named member up the declared superclass/interface chain, matching virtual dispatch. `Lookup.findClass`, array class names (`"[Lapp.Item;"`), the names passed to `AtomicIntegerFieldUpdater`/`AtomicLongFieldUpdater`/`AtomicReferenceFieldUpdater.newUpdater`, and classes used as a `ResourceBundle.getBundle` base name (with their locale variants) are covered the same way, as are the members and types a serializable lambda records by name. In a cross-artifact assembly the target may live in a sibling artifact. Where the receiver type or member name cannot be resolved statically (a non-constant expression, a dynamically computed owner), the scanner reports a warning instead of guessing, and the member is left to whatever explicit keep rule the caller supplies — it never widens the keep set from an unresolved call. The opt-in `--experimental-reflection-scan` goes one heuristic step further: for a `Class.forName`/`ClassLoader.loadClass` name that is *built* dynamically yet carries a constant fragment matching an application package, it emits an advisory warning (keeping nothing) so a dynamic reference that renamed classes will not match at runtime is at least visible; it is off by default and never keeps anything on its own, because the heuristic can produce false positives. It follows the name argument's dataflow rather than scanning a straight-line window, so it sees a fragment whether javac compiled the concatenation to a `StringBuilder` chain (Java 8) or a `makeConcatWithConstants` site (Java 9+, whose constants live in the bootstrap arguments, not as `LDC`s) or read it from a `static final String`, and it ignores an application-package literal that merely sits near the call without flowing into its argument. Separately, when a `META-INF/services` registration pins an application provider class (kept unrenamed so `ServiceLoader` still resolves it), obfuscation warns and names the resource, the pinned class and the lever (exclude the resource to let it rename). `MethodHandles.Lookup.unreflect*` (which starts from an already-obtained `Method`/`Field`/`Constructor`) and reflective calls reached only through a non-constant string are out of scope by the same reasoning: they resolve through a reflective object the scanner already protects at its own point of origin, or they carry no name the scanner could read statically. [JavaAdvancedConstructsDifferentialTest](../obfaryn-standard/src/test/kotlin/com/peco2282/obfaryn/core/JavaAdvancedConstructsDifferentialTest.kt) exercises the `MethodHandle`/`VarHandle` path end-to-end through the full pipeline (rename, string/number obfuscation, control flow, call indirection), alongside sealed-interface record-pattern `switch`, `invokedynamic` lambdas/method references, `ServiceLoader` (including its packaged `META-INF/services` provider file), try-with-resources suppressed-exception ordering, and `volatile`/`Atomic*` state. [KotlinAdvancedConstructsDifferentialTest](../obfaryn-standard/src/test/kotlin/com/peco2282/obfaryn/core/KotlinAdvancedConstructsDifferentialTest.kt) covers sealed classes, `object` singletons, companion-object factories/state, inline functions, extension functions with out-of-order named arguments, and `enum.entries` the same way.
