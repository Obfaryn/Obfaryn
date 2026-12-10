# Performance measurement

These benchmarks are synthetic and host-sensitive. They establish relative, repeatable numbers for
regression tracking on a fixed machine; they are not Paper/Spring Boot server guarantees and do not
establish absolute throughput for any real application. Run them apart from builds and tests, and
treat small deltas on shared CI runners as noise.

Choose the measurement that matches your question; the four tools measure different things:

| Tool | Question it answers | Main output |
| --- | --- | --- |
| `obfaryn-benchmarks` (JMH) | What is the steady-state cost of one transformed call? | JIT-warmed per-call overhead against the same unobfuscated method |
| `scripts/performance/run.py` | How do whole tick-like variants compare? | Multi-fork latency percentiles for `original`/`protected`/`prepared`/`hotpath` |
| `scripts/performance/virtualization.py` | What does isolated VM dispatch cost? | Multi-fork percentiles and allocation per call for virtualized versus plain bytecode |
| `scripts/performance/process.py` | What does the obfuscation process itself cost? | Wall/CPU time, peak RSS, and GC activity—not output-JAR runtime behavior |

Every `results.json` these write now also carries `os`, `cpu`, `cpuCount` and `gitCommit`
(from `scripts/performance/environment.py`, or JMH's own `# VM version` line) so a result can be
traced back to the machine and commit that produced it.

## Per-call overhead — `obfaryn-benchmarks` (JMH)

A JMH module measuring one transformation pass's isolated per-call cost: `@Setup(Level.Trial)`
obfuscates a small fixture (`bench.Workload`) once per trial with exactly one pass enabled
(string encryption, number obfuscation, lightweight control flow, call indirection, or call
indirection + prelink), binds the original and transformed method as a [`MethodHandle`] via
`unreflect`, and each `@Benchmark` calls it through `invokeExact` with a JMH `Blackhole` sink so
the JIT cannot eliminate the call (`PassOverheadBenchmark`). `ReflectionBenchmark` separately
measures a direct call vs. `MethodHandle#invokeExact` vs. `Method#invoke`, which is the floor the
other benchmarks' choice of `invokeExact` is read against. `VmShapeBenchmark` measures
VM-virtualization overhead on 4 instruction shapes — an ordinary method call, array access,
allocation (boxing plus array/`Object[]` construction), and exception handling (both the
non-throwing and throwing path) — built the same way `virtualization.py` builds its `hot`/`tiny`
pair (every other pass off in both jars, so the only difference per pair is whether that one
method is virtualized). Renaming is explicitly disabled in the fixture config so every variant
resolves the same class/method name without needing a mapping file.

This does not replace VM-dispatch percentile/variance reporting across JVM forks
(`virtualization.py` already does that, for 3 instruction shapes — `hot`, `tiny` and `branch`) or a
whole tick workload (`run.py` already does that); it exists to isolate one pass's — or, for
`VmShapeBenchmark`, one instruction shape's — per-call cost under JIT-warmed, steady-state
conditions, which neither of those two scripts is designed to report.

```bash
./gradlew :obfaryn-benchmarks:jmhJar
# Prefer running the self-contained fat jar directly; see the note below.
java -jar obfaryn-benchmarks/build/libs/obfaryn-benchmarks-*-jmh.jar -f 2 -wi 3 -i 5
```

**Known issue — run the jar directly, not `./gradlew :obfaryn-benchmarks:jmh`.** In this
repository's environment, invoking the `jmh` Gradle task directly fails every benchmark with
`NoSuchMethodError: ClassWriter.hasFlags` from `org.objectweb.asm.util.CheckMethodAdapter`
(`--verify-output`'s bytecode verification step), even though `:obfaryn-benchmarks:dependencies
--configuration jmhRuntimeClasspath` resolves `org.ow2.asm:*` to a consistent `9.11` throughout.
Building `jmhJar` and running the resulting fat jar directly with `java -jar` (JMH's own documented
primary invocation, not a workaround specific to this project) runs cleanly. This points at
Gradle's own worker-process classloading rather than anything in `obfaryn-benchmarks`'s declared
dependencies, but has not been root-caused further; re-check it if the Gradle/JMH-plugin version
changes.

A short (`-wi 2 -i 3 -w 300ms -r 300ms`, one fork) run on this JDK 21 Temurin host gave (ns/op,
noisy at this iteration length — treat only the order of magnitude and direction as indicative,
not the precise values):

| Benchmark | Original | Transformed |
| --- | --- | --- |
| String encryption | ~15.5 | ~24.6 |
| Number obfuscation | ~4.0 | ~5.5 |
| Control flow (light) | ~6.2 | ~7.7 |
| Call indirection | ~4.1 | ~3.6 |
| Prelink | ~4.1 | ~3.8 |
| Reflection: direct / `MethodHandle#invokeExact` / `Method#invoke` | 0.4 / 3.7 / 7.1 | — |

`VmShapeBenchmark` (same short run) — virtualization's interpreter overhead is large and shape-dependent, as expected; `exceptionHandlingVirtualized` only covers the non-throwing path, `*Throwing` the throwing one (JVM exception fill-in-stack-trace cost dominates there regardless of virtualization):

| Shape | Original (ns) | Virtualized (ns) |
| --- | --- | --- |
| Method call | ~5 | ~100–130 |
| Array access | ~5 | ~1300–1850 |
| Allocation | ~5 | ~600–3500 |
| Exception handling (no throw) | ~5 | ~80–110 |
| Exception handling (throwing) | ~1400–2300 | ~2200–2900 |

These figures came from 1 fork, 1–2 iterations of 200–300ms each — enough to confirm the benchmarks run correctly and that virtualized array/allocation shapes cost far more than the `hot`/`tiny` pair's ~14×/~2.3× (consistent with array/allocation bridging more JDK calls per op than a tight integer loop), not enough to treat the specific multiples as stable. A longer run is needed before drawing conclusions about which shape to prioritize for Phase 3's allocation work.

Call indirection and prelink show no measurable overhead at this scale — expected, since once the
`invokedynamic` call site is linked (prelink caches its resolved target ahead of first use, while
the JVM still links the site on first use; call indirection links lazily on first call) a
steady-state call is an ordinary `MethodHandle` invocation, not meaningfully different
from the direct call it replaced. String encryption's decode cost (Base64 decode + a per-byte XOR
loop) is paid once per literal: the decoded `String` is cached in a per-class slot after the first
call (see "String/number encryption steady-state" below for the measured first-call versus warm cost). A longer, multi-fork run (`-f 3 -wi 5 -i 10`, no explicit `-w`/`-r`, ~15–20 minutes) is needed
before treating any of these as more than a smoke-test-scale sanity check; this was not run here.

## Comparing runs across commits — `scripts/performance/compare.py`

The gates in the sections below compare a variant with its control inside one run, so they cannot see a slow drift
over many commits. `compare.py BASELINE.json CURRENT.json` compares two `results.json` files of the
same benchmark (`run.py`, `virtualization.py` or `encryption.py`), using only quantities that are
meaningful across runs: the host-normalized ratios (`ratios`, `virtualOverOriginal`,
`encryptedOverPlain`) and the deterministic sizes (`sizeBytes`, `addedRuntimeClasses`, `sizeRatios`).
Absolute nanoseconds are never compared. A value regresses when it rises beyond its tolerance:
`--max-regression` (default +25%) for warm ratios, `--max-cold-regression` (default +100%, first-call
timing is far noisier) for `coldNs` ratios and `--max-size-regression` (default +2%) for sizes.
Improvements are listed but never fail. Exit status is `0` (no regression), `1` (regression) or `2`
(not comparable: different schema, fixture/workload hash or benchmark). Differing Java, OS, CPU or CPU
count only print a warning, since ratios cancel host speed only partly: treat a borderline result
across different environments as inconclusive.

Keep each run's `results.json` as the baseline (the Verification workflow already uploads them as
artifacts) and run it on a quiet host; on a shared runner the warm tolerance has to be loose, which is
why it is a local/manual tool and not a CI gate. `python3 scripts/performance/compare.py --self-test`
covers the classification and runs in CI.

## Output-size gate — `scripts/performance/size_gate.py`

Sizes are deterministic, so unlike latency they can gate CI. `size_gate.py` builds the tick workload, protects it with
`run.py`'s options (fixed seed, with and without `--prelink-calls`) and compares the uncompressed class bytes with the
checked-in `size-baseline.json`; growth beyond `--max-size-regression` (default +2%) fails. Uncompressed entry sizes
are used so the zlib build does not matter. After an intended size change run `size_gate.py --update` and commit the new
baseline with the change. It covers this one workload, not every program.

## Synthetic tick workload — `scripts/performance/run.py`

Compiles a Java 8 tick workload, transforms it (strong protection, control flow, call indirection,
integer arithmetic), and compares `original`, `protected`, `prepared` (prelinked) and `hotpath`
(a class-level `@HotPath` control group) over several JVM forks. Reports cold invocation, warm
latency percentiles, per-tick allocation, and a bit-identical checksum across variants. Writes
`build/performance/results.json`. Optional local gates: `--max-p99-ratio`, `--max-extra-bytes-per-tick`.

When the build has a prelinked case, the results carry a derived `prelink` block: the resolved site
count, the up-front `prelinkNs` and its per-site cost, and the prelinked build's first-call latency
against the un-prelinked `protected` build and against plain bytecode. Prelink **prepares and
caches the target ahead of first use** — it resolves the target handle and caches a fixed
`CallSite` up front so the first real call does not pay that preparation; it is bounded by site
count (chunked by the generator). The JVM's own `invokedynamic` linkage and the JIT work still
occur at first use, so prelink does **not** remove the link/JIT cost or change steady-state latency. The block is absent when no prelink data was
measured, so an unmeasured cost is never implied. The aggregation that produces medians, ratios and
this block is covered by `python3 scripts/performance/run.py --self-test` (no JVM/Gradle build).

**Measured (JDK 25 Temurin, Linux x86-64, 6 CPUs, shared host; 3 forks, 1,024 entities; indicative only).**

| Variant | cold first tick | warm p50 | warm p99 | alloc/tick | output JAR |
| --- | ---: | ---: | ---: | ---: | ---: |
| `original` | 3.4 ms | 1.32 µs | 2.51 µs | 0 B | 540 B |
| `protected` | 44.5 ms (13.1×) | 1.32 µs (1.00×) | 2.71 µs (1.08×) | 0 B | 4,126 B |
| `prepared` (prelinked) | 18.8 ms (5.5×) | 1.34 µs (1.02×) | 2.79 µs (1.11×) | 0 B | 6,192 B |
| `hotpath` | 1.3 ms (0.39×) | 1.34 µs (1.02×) | 2.46 µs (0.98×) | 0 B | 756 B |

The `prelink` block for the prepared build resolved 7 `invokedynamic` sites in 30.7 ms up front
(≈4.4 ms per site on average; the per-site split was not measured). The prelinked first
tick is then 2.4× faster than the un-prelinked `protected` one (18.8 ms against 44.5 ms), but that
comparison leaves the up-front time out: prelink plus first tick is ≈49.5 ms against 44.5 ms for
`protected`, about 11% more. On this fixture prelink therefore **moves** the link cost to the call that
asks for it; it does not reduce the total, which is exactly the claim above, and it should be used when
you want the cost to land at a chosen moment (for example plugin enable) rather than inside the first
latency-sensitive tick. Steady state is unchanged within noise (p50 within 2%, p99 within about 11%), and
the output grows with the extra prelink runtime. The control group (`@HotPath`) shows the transform's
first-call tax is absent when a class is excluded, and that the `original` cold figure is mostly the JVM's
own first-call cost. Caveats: a small synthetic workload, one shared host, and a first-tick time that is
dominated by one-off `invokedynamic` infrastructure initialization; do not read the absolute
milliseconds as a Paper server figure.

## Virtualization dispatch — `scripts/performance/virtualization.py`

Isolates the interpreter cost of method virtualization. Both jars run through the engine with every
ordinary pass disabled; the only difference is that the measured method is virtualized in one and
left as plain bytecode in the other. Three targets are measured:

- `hot` — a fixed, dispatch-heavy integer loop, so a call's cost is dominated by VM instruction
  dispatch/decode.
- `tiny` — a few operations, so a call's cost is dominated by per-invocation plumbing (frame
  acquire/release, thread-local pool, argument marshalling, return boxing).
- `branch` — a control-flow-heavy loop whose cost is dominated by data-dependent comparisons and
  jumps, isolating how the VM dispatches branches rather than arithmetic throughput. Measurement
  only; the interpreter is unchanged.

`VmBenchmark.java` reports cold first call, warm p50/p95/p99, per-call thread allocation, and a
checksum that must match between the original and virtualized jars (behavioral equivalence guard).
The `virtualOverOriginal` ratios include `coldNs` alongside the warm percentiles: a virtualized
method's first call (interpreter classload + link) is a distinct axis from its steady-state dispatch,
the same separation `run.py` makes. Writes `build/performance-vm/results.json`. `--max-p99-ratio` is
an optional local gate for a fixed, quiet host only.

#### `runtimeGroupSize` sweep

`--virtualization-runtime-group-size N` chunks the virtualized methods into `ceil(methods / N)`
specialized interpreter classes, so a smaller group size means more, smaller interpreter classes and
a larger one means fewer, larger ones shared across methods. Pass `--runtime-group-size N`
(repeatable) to sweep the knob: for each size the script builds a virtual variant and records, in a
`groupSizeSweep` entry, the output JAR size, the number of added runtime classes (virtual minus
original `.class` entries), and the per-method cold/warm figures. This isolates the knob's
**structural** cost — output size and first-call classload — from steady-state dispatch, which should
stay ~flat across sizes since each method's interpreter logic is unchanged. With the three-method
fixture, sizes `1`/`2`/`≥3` split into `3`/`2`/`1` interpreter groups. The sweep is opt-in; the
default run uses the engine default group size and keeps the existing `virtualOverOriginal` shape
that `strength-cost-card.py` reads. The aggregation and group-count arithmetic are covered by
`python3 scripts/performance/virtualization.py --self-test` (no JVM/Gradle build).

### Measured characterization (JDK 21 Temurin, Linux x86-64, shared host)

Indicative medians over three forks (300k warm calls each); absolute numbers vary by host:

| Target | native p50 | virtualized p50 | virtualized/native | alloc/call |
| --- | --- | --- | --- | --- |
| `hot` (dispatch-bound) | ~0.64 µs | ~9.1 µs | ~14× | ~40 B |
| `tiny` (invocation-bound) | ~30 ns | ~70 ns | ~2.3× | ~40 B |

Run-to-run p50 variance on the shared host was ≈ ±9%. The ~40 bytes/call is the boxed interpreter
return plus the argument array built at the call site.

#### Measured `runtimeGroupSize` sweep (JDK 25 Temurin, Linux x86-64, 6 CPUs, shared host)

One run of `--runtime-group-size 1 --runtime-group-size 2 --runtime-group-size 3` over the three-method
fixture (three forks per variant; the original, un-virtualized jar is 658 B):

| Group size | interpreter groups | output JAR | added runtime classes | `hot` p50 | `hot` cold | `tiny` p50 | `branch` p50 |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 3 | 18,757 B | 3 | 11.9 µs | 6.3 ms | 140 ns | 5.55 µs |
| 2 | 2 | 13,418 B | 2 | 15.2 µs | 5.2 ms | 150 ns | 5.54 µs |
| 3 | 1 | 8,369 B | 1 | 15.3 µs | 5.7 ms | 140 ns | 5.60 µs |

Size behaves as expected: each additional interpreter group adds about 5 KB (≈5.0–5.3 KB here), so group
size is a direct output-size lever. The first call (`coldNs`, interpreter classload and link) did not
grow with the number of groups (5–6 ms for `hot`, 3.1–3.6 ms for `tiny`), because only the groups a
method actually uses are loaded; the differences are within what this host's noise allows. Steady-state
dispatch is flat for `tiny` and `branch`, but `hot`'s median latency at size 1 was about 22% lower
(11.9 µs against 15.2–15.3 µs) in this run. That is larger than the ±9% run-to-run variance noted above, so it may be real
(a smaller, per-method interpreter class is likelier to keep the JIT's type profile and inlining
specific to one method), but a single sweep on a shared host with a three-method fixture does not
establish it; repeat it before choosing a group size for speed. Use it for size: smaller groups cost
about 5 KB each, larger groups save that and, on this evidence, may cost some hot-loop speed.

### Optimization notes

Virtualization deliberately trades execution speed for analysis resistance, so the interpreter's
overhead is largely inherent and must not be reduced by weakening the VM (e.g. lowering virtualized
code back toward plain JVM instructions). Two protection-neutral candidates were prototyped and
measured against the baseline above:

- Hoisting the per-instruction exception-handler search out of the dispatch loop.
- Collapsing the two per-invocation thread-local lookups into one.

Neither produced a change distinguishable from the ≈ ±9% host variance (the invocation-bound `tiny`
target, where the thread-local change should matter most, showed 0%). HotSpot already optimizes both
paths well on JDK 21, so neither change was kept. Use the benchmark on a fixed, low-noise host to
re-evaluate before adopting any interpreter micro-optimization, and keep `@HotPath`/explicit
exclusion as the supported way to keep latency-critical methods out of virtualization entirely.

## String/number encryption steady-state — `scripts/performance/encryption.py`

Isolates the per-call cost of string and number obfuscation. Each measured `bench.Crypto` method
returns a single literal. For numeric literals the warm per-call delta is the arithmetic decode the
transform adds on **every call**; for string literals the first call decrypts and populates the
cache, and warm calls return the cached `String`, so the warm string delta measures that cached path
rather than per-call decoding. Any cost that is not amortized shows up directly (unlike a one-time
link). Three variants
are compared with everything else (control flow, renaming, constant-field extraction) disabled:
`plain` (encryption off), `encrypted` (string + number obfuscation on), and `hotpath` (the class
annotated `@HotPath`, the supported way to keep a method out of body obfuscation — the control group,
which should track `plain`). `EncryptionBenchmark.java` reports warm p50/p95/p99, cold first call and
per-call allocation, and a checksum that must match across variants (behavioural-equivalence guard);
the `encryptedOverPlain` ratios (and the `hotpath` ratio) include `coldNs`. Writes
`build/performance-encryption/results.json`. `--max-p99-ratio` is an optional local gate for a fixed,
quiet host. The aggregation is covered by `python3 scripts/performance/encryption.py --self-test`.

**Measured (JDK 25 Temurin, Linux x86-64, 6 CPUs, shared host; 3 forks, `text`/`number` literal, current code).**
The warm per-call figures are indistinguishable from `plain`; the per-call timer resolution on this host is
tens of nanoseconds, so deltas below that cannot be seen. What is visible is the first call.

| Method | Variant | cold first call | warm p50 | warm p99 | alloc/call |
| --- | --- | ---: | ---: | ---: | ---: |
| `text` | plain | 0.20 ms | 61 ns | 341 ns | 0 B |
| `text` | encrypted | 1.78 ms (≈9×) | 61 ns | 390 ns | 0 B |
| `text` | `@HotPath` | 0.18 ms | 70 ns | 391 ns | 0 B |
| `number` | plain | 1.19 ms | 70 ns | 361 ns | 16 B |
| `number` | encrypted | 1.26 ms | 70 ns | 391 ns | 16 B |
| `number` | `@HotPath` | 0.97 ms | 50 ns | 341 ns | 16 B |

Output size for the one-class fixture: 543 B plain, 2,017 B encrypted, 625 B `@HotPath` (decoder and cache
scaffolding, a fixed cost of the transform). Zero allocation per call confirms the string path serves the
cached `String` after the first call. The `number` figures carry a 16 B boxing allocation in every variant
(harness artifact), and the arithmetic decode shows no measurable cost here, probably because HotSpot
folds it. Caveats: one tiny fixture, one host, a harness that times single calls, so this cannot rule out
a small per-call cost in larger methods or interpreter/C1-only code; treat it as "no steady-state tax found
at this resolution", not as "free".

**Budget guidance.** The cost to budget for is the first use of each literal (decode plus cache fill, and
class initialization of the generated scaffolding), not a steady per-call tax: expect it on startup and
cold paths. Warm calls were not measurably slower. Where first-call latency matters, annotate a latency-critical
method or class with `@HotPath` (the control group above), or exclude it, and rely on the per-method
budgets (`--max-added-instructions`, `--max-growth-percent`) to bound the rest. Use `encryptedOverPlain.coldNs` to judge the
first-use cost for your own literals; the warm `p50` ratio was ≈1.0 here.

## Output size — `scripts/performance/run.py --max-size-ratio`

`run.py` records each case's output JAR size and its ratio to the original input (`sizeBytes`,
`sizeRatios`), on the same build as the latency numbers. Output size is far less host-sensitive than
latency, so `--max-size-ratio <r>` is a more reliable CI/local gate than the timing gates: it fails
when the `protected` build's JAR exceeds `r`× the original. Structural budgets already bound per-class
growth during transformation; this gate catches a whole-artifact size regression after the fact.

**Where the growth comes from, and what is safe to reduce.** A protected archive is larger than its
input almost entirely because of *added bytecode*: injected helper methods and fields, extracted
string/number constant tables, control-flow scaffolding, call-indirection/prelink runtime classes,
and — when enabled — the virtualization interpreter classes. That growth is inherent to the
transforms and is bounded per class by the structural budgets (`--max-added-instructions`,
`--max-growth-percent`, generated-method and class-file limits); shrinking it further means doing less
obfuscation, which is a protection decision, not a size bug. Two size levers are genuinely free of any
protection trade-off and are already applied: `--strip-debug-info` (on by default) removes line-number
and local-variable tables, and the writer now emits the archive at **maximum deflate compression**
(`Deflater.BEST_COMPRESSION`) — a pure, deterministic size reduction over the JDK default level with
no effect on class semantics or on reproducible-build byte-stability. Beyond those, treat a size
increase as expected and use `--max-size-ratio` to catch an *unexpected* jump rather than to chase the
baseline down.

The deflate lever is small. Recompressing the same entries at level 6 (JDK default) and level 9
(JDK 21 Temurin, Linux x86-64, shared host; best of 5 timed in-process runs after 2 warm-up runs, one
JVM, so indicative only) gave:

| JAR | uncompressed | level 6 | level 9 | size change | compress time (6 → 9) |
| --- | ---: | ---: | ---: | ---: | ---: |
| `asm-tree` (obfuscated) | 68,842 | 37,952 | 37,875 | −0.20% | 4 → 3 ms |
| `asm-commons` (obfuscated) | 112,469 | 55,905 | 55,826 | −0.14% | 5 → 4 ms |
| `obfaryn-core` (obfuscated) | 395,419 | 217,063 | 216,855 | −0.10% | 13 → 13 ms |
| `obfaryn-standard` (obfuscated) | 1,038,631 | 523,398 | 522,672 | −0.14% | 32 → 36 ms |
| `kotlin-stdlib` (unobfuscated) | 4,657,001 | 1,881,581 | 1,878,178 | −0.18% | 145 → 186 ms |

So maximum compression saves roughly 0.1–0.2% and costs at most tens of milliseconds per JAR on these
inputs; it is kept because it is free, but it does not move the size ratio, and a configurable level
would not be worth its surface. Real size reduction has to come from doing less, not from the
compressor.

### Re-measurement and allocation breakdown (current code, JDK 21 Temurin, same host)

Re-running `virtualization.py` on the current code (`--forks 2 --warmup 50000 --measured 50000`)
reproduced the characterization above: `hot` 640 ns → 9120 ns (14.3×), `tiny` 60 ns → 95 ns (1.6×,
within this host's run-to-run noise of the ~2.3× figure above), ~40 B/call for both — the prior
numbers are still representative, not stale.

`obfaryn-benchmarks`' `VmShapeBenchmark` (JMH, `-prof gc`) breaks the ~40 B/call figure down for
instruction shapes beyond `hot`/`tiny`. Unlike the timing numbers, JMH's `gc.alloc.rate.norm` is
essentially noise-free even over a short run (±0.03 B/op), so these byte counts are trustworthy
even though the accompanying ns/op figures (small sample, reported in the JMH module section
above) are not:

| Shape | B/op (virtualized) |
| --- | --- |
| Method call (`plain`) | 24 |
| Exception handling, no throw | 24 |
| Array access | 112 |
| Allocation (boxing + array/`Object[]` construction) | 200 |
| Exception handling, throwing | 792 (728 of which is the JVM's own stack-trace capture, present unvirtualized too) |

24 B/op matches the documented "boxed interpreter return plus the argument array" explanation —
except the return here isn't actually boxing-allocated: the benchmark's arguments stay within
`Integer`'s `-128..127` internal cache, so only the call site's `int[] arguments` array allocates.
A method called with values outside that cache would allocate the box too; this benchmark's choice
of argument happens to hide that half of the figure.

`arrayWork`'s array construction and `allocWork`'s boxing/array/`Object[]` construction are not
native VM instructions; they go through the generic bridge dispatch (opcode 48 in
`VirtualizationRuntime.executeTyped`), which builds a fresh `Object[] bridgeArguments` per bridge
call (`VirtualizationRuntime.java`'s `case 48`). That — not the already-pooled per-invocation frame
(`acquireFrame`/`releaseFrame`, a `ThreadLocal<ArrayDeque<Object[]>>`) — is the dominant allocation
source once a virtualized method does anything the VM doesn't have a native instruction for: array
construction, object construction, boxing/unboxing method calls, and (per `case` around line 435)
one `new Object[] { failure }` per exception-handler type check while searching for a matching
`catch`.

**Considered and not implemented:** pooling `bridgeArguments` (and the exception-handler-search's
`Object[] { failure }`) the same way frames are already pooled. Not pursued, for two reasons:

- The bytes involved (tens to a few hundred per op) are far smaller than the dispatch/call overhead
  dominating these shapes' actual ns/op cost (hundreds to several thousand ns) — allocation/GC
  pressure is not the bottleneck here at any realistic call rate, so removing it would not move the
  wall-clock number by a measurable amount, which is exactly the "measured improvement within
  noise" case Phase 3's adoption bar excludes.
- Doing it *safely* is nontrivial: unlike the frame pool, a shared mutable buffer for bridge
  arguments must stay correct if executing a bridge call re-enters virtualized execution on the
  same thread (e.g. a bridged constructor or static initializer calling back into virtualized
  code). That needs the same LIFO per-thread stacking the frame pool already uses, not a single
  reusable slot — real complexity to add to a correctness-critical, heavily-tested component for an
  effect this analysis does not expect to be measurable.

No further dispatch-loop candidate was found beyond the two already tried above; `configuration(i)`
calls are build-time-inlined to constant expressions (not real calls) before the output is written,
so the loop's per-iteration `configuration(9) + pc++ * width` is already just inlined-constant
arithmetic, not a method call.

## Obfuscation-process cost: per-pass elapsed time

`PipelineExecutor` records each pass's wall-clock duration (`System.nanoTime()` around that one
pass's `transform()` call) as an `elapsedNanos` metric on its `TransformerReport`, alongside the
existing pass-specific metrics (`transformed`, `indirectedCalls`, …). It is written through
unchanged by `TransformationReportWriter` (schemaVersion 2's `metrics` map is already open-ended —
see [docs/protection.md](protection.md)), so it needs no transformation-report schema bump.

`scripts/report-summary.py` surfaces it as `elapsedMillis` per pass and as a summed
`total.elapsedMillis`, in its JSON, text and HTML output — a `--transformation-report
methods.json` run shows where obfuscation time went, pass by pass, for any already-generated
report (no obfuscation re-run needed):

```
[call-indirection] methods=9 applied=8 skipped=1 rejected=0 growth=238.6% near-limit=0 time=23.533ms
```

This is a one-run, one-process wall-clock figure (profiling-grade, same spirit as the CLI's own
`--report`/`--transformation-report` flags), not a JMH-grade steady-state measurement with forks
and warmup; use `obfaryn-benchmarks` (above) for that. It does, however, directly answer which
pass costs the most of the engine's own processing time on a given input — class-hierarchy
analysis, renaming, frame recomputation and JAR read/write costs are not yet broken out
individually beyond the existing per-pass granularity; doing so would mean instrumenting
`TransformationEngine`/`JarWriter` themselves, which remains for a later pass at this.

## Whole-process cost — `scripts/performance/process.py`

The per-pass `elapsedNanos` figures above only cover time spent inside `transform()` calls. This
script measures the obfuscation JVM process as a whole — wall-clock time, user/system CPU time,
peak resident set size, and garbage-collection activity — which is the figure that actually governs
a CI job's timeout or a build machine's sizing. It generates a synthetic 80-class/15-method-per-
class application (closer to a real plugin jar's class/method count than the single-class fixtures
the other scripts use, since class-hierarchy analysis, rename-mapping and call-graph cost scale
with class/method count, not loop iterations), obfuscates it under `--protection strong` with
control flow, call indirection and integer arithmetic enabled, and wraps each run in GNU `time -v`
(CPU/RSS) plus `-Xlog:gc` (GC count and total pause time). Writes
`build/performance-process/results.json`. Requires Linux's GNU `time` (not macOS's BSD `time`).
Optional local gates: `--max-wall-seconds`, `--max-rss-mb`.

Three forks on this JDK 21 Temurin host (80 classes × 15 methods, default `-Xmx512m`):

| Metric | Median |
| --- | --- |
| Wall-clock time | ~3.2 s |
| User CPU time | ~9.1 s (multi-threaded JIT/GC, hence > wall time) |
| Peak RSS | ~368 MB |
| GC pauses | 7, ~89 ms total |
| Output size | ~617 KB (from a ~145 KB input) |

Most of this is JVM startup and JIT warmup rather than engine work proper — the same synthetic
input obfuscated through `report-summary.py`'s pass-level `elapsedMillis` totals well under a
second of actual `transform()` time (see the section above). This script does not distinguish
start-up/classpath-scan cost from per-pass cost; use it alongside, not instead of, the per-pass
figures when investigating where process time goes.
