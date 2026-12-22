# Protection-strength evaluation

This is the framework for deciding whether a candidate protection-strength feature earns its place
before it ships. It exists because "looks complex" is not evidence of strength: a transform can be
elaborate and still be recovered quickly, or cheap-looking and genuinely raise an analyst's cost.
The framework forces that question to be answered with evidence on two axes — the **cost** the
feature imposes (measured) and the **recovery cost** it imposes on an analyst (structured and
honest) — and makes a filled-in evaluation record a precondition for merging a strength feature.

It does not produce a single "strength score". The axes measure different things on different
workloads, and collapsing them into one number would re-create the shortcut this framework exists to
prevent. A decision reads both axes together; the tooling only lays the evidence out and checks it is
present.

Scope and limits, in the house style of [performance.md](performance.md): the cost axis is synthetic
and host-sensitive (relative, repeatable numbers for one machine, not absolute guarantees); the
recovery-cost axis is a structured, honest account of analyst effort, **not** a fabricated attacker
time/cost benchmark. Neither axis establishes live Paper/Spring Boot behavior, all JVM/OS
combinations, or commercial readiness. The precedent this generalizes is
[experiments/limited-vm-recovery-evaluation.md](experiments/limited-vm-recovery-evaluation.md), which
applied exactly this posture and concluded a feature gave no practical resistance, so it was pulled.

## The two axes

### Cost axis (measured)

Reuse the existing tools under [`scripts/performance/`](../scripts/performance); each answers a
different cost question (see [performance.md](performance.md) for how to run them). Do not build new
measurement machinery where one of these fits.

| Cost question | Tool | Figure |
| --- | --- | --- |
| Steady-state per-call overhead of one pass | `obfaryn-benchmarks` (JMH) | JIT-warmed per-call ns against the same unobfuscated method |
| Whole-workload latency + allocation + cold first call + output size | `scripts/performance/run.py` | multi-fork p50/p95/p99 and cold ratios, bytes/tick, and per-case JAR size |
| Isolated VM-dispatch cost | `scripts/performance/virtualization.py` | multi-fork percentiles and allocation per call, virtualized vs plain |
| Engine process footprint (build-time) | `scripts/performance/process.py` | wall/CPU time, peak RSS, GC activity, output bytes |

`run.py` reports **cold-start as its own ratio**, separate from the warm percentiles: a linked
`invokedynamic` site's steady-state cost and its one-time cold-link cost are different axes, and (per
[AGENTS.md] and [performance.md](performance.md)) `--prelink-calls` does **not** remove the first-use
link/JIT cost. It also records **output JAR size per case** on the same build as the latency numbers,
so size and speed travel together for one feature.

[`scripts/strength-cost-card.py`](../scripts/strength-cost-card.py) composes a feature's cost axis
into one card from the `results.json` files those tools already wrote — it runs no benchmark. It
normalizes steady-state latency, cold-start, allocation, output size and engine-process cost into one
view, keeps each number's source tool and host/commit provenance, reports any axis with no backing
file as a **gap** rather than guessing it, and never emits a composite score:

```bash
python3 scripts/strength-cost-card.py --feature my-feature \
  --claim "raises recovery cost of arithmetic-heavy methods" \
  --record docs/experiments/my-feature-evaluation.md \
  --results build/performance/results.json \
  --results build/performance-process/results.json
```

### Recovery-cost axis (structured, honest)

This axis is deliberately **not** a fabricated attacker benchmark — no invented wall-clock "it would
take an attacker N hours". It follows the precedent's method:

- A **pre-registered behavioral-readability rubric**: enumerate the observable behaviors of each
  target (conditions, return values, state side-effects), fixed before evaluating, and score how many
  were recovered (`N/N items`).
- A **structured description** of the analyst steps the feature forces (what wrappers/decoders must
  be found, what transforms inverted, what must be traced), and **what survives** in the JAR.
- An **explicit "not scored" list**: analyst wall-clock/workload, original variable names and intent,
  and generalization to other methods are not part of the rate. Stating this is what keeps the score
  honest.

For a decompiler-targeted feature, `scripts/decompiler-resilience.py` supplies one reproducible,
version-pinned input to this axis: the recompile-recovery **drop** (baseline minus obfuscated) for
CFR, Vineflower and Procyon over an original/obfuscated pair. It supports the structured writeup; it
does not replace it, and it is not a strength score — it measures structured decompilers only (a
bytecode-direct reader is out of scope), so a drop there is evidence about those tools, not proof an
analyst is blocked.

The rigor is **tiered by the claim the feature makes**:

- **informational / moderate** claims: the structured recovery-cost writeup and rubric above are
  required for every feature.
- **strong** resistance claims additionally require a **blind JAR-only manual recovery** — a separate
  evaluator given only the output JAR (no names, mapping, source, test conditions, or other
  evaluators' results), as in the precedent. A strong claim that no one has tried to break blind is
  not evidence.

## The gate: a strength feature cannot merge without a complete record

Every candidate protection-strength feature ships with a completed evaluation record, written from
the template in [experiments/strength-evaluation-template.md](experiments/strength-evaluation-template.md)
and committed under `docs/experiments/`. The record carries both axes, the measurement provenance,
and a decision line (ship / don't ship / ship with scope guidance).

The record's required sections are marked with language-neutral `<!-- eval:... -->` markers so the
same check works on the English and Japanese records.
[`scripts/strength-evaluation-check.py`](../scripts/strength-evaluation-check.py) is the mechanical
gate: it verifies the record exists and every required section is filled (not empty, not a `TODO`
placeholder), and that a `strong` claim also carries a filled blind-recovery section. It judges
presence and completeness, **not** whether the feature is strong — that is a human reading of the
record. Its exit status mirrors `obfaryn abi-diff` (0 complete, 1 incomplete, naming the gaps), so it
drops into a pre-merge or CI check by exit code:

```bash
python3 scripts/strength-evaluation-check.py docs/experiments/my-feature-evaluation.md
```

**Checklist — before merging a strength feature:**

1. Measure the cost axis with the matching `scripts/performance/` tool(s) for the feature.
2. Compose the cost card (`strength-cost-card.py`) and record its numbers, with provenance, in the
   evaluation record.
3. Fill the recovery-cost axis: rubric, structured description, explicit non-scored list. If the
   feature makes a **strong** claim, run and record a blind JAR-only manual recovery.
4. Write the decision line, grounded in both axes, not in apparent complexity.
5. Run `strength-evaluation-check.py` against the record; it must exit 0.

A low cost does not by itself justify shipping, and a high cost does not by itself prove strength.
The decision is the cost weighed against the recovery cost — recorded, not assumed.

## The existing data points in this framework

The numbers Obfaryn already states are expressed on the cost axis above; the recovery-cost axis for
each is the writeup a feature's own evaluation record carries.

| Feature | Cost axis (measured) | Where |
| --- | --- | --- |
| Lightweight control flow | steady-state ~6ns → ~8ns per call (JMH) | [performance.md](performance.md) |
| Method virtualization | VM dispatch ~14× on the dispatch-bound shape, ~40 B/call | [performance.md](performance.md) |
| Call indirection / prelink | no measurable steady-state overhead once the site is linked; cold-link and site-bounded prelink cost is a separate axis, and prelink does not remove first-use link/JIT cost | [performance.md](performance.md), [AGENTS.md] |
| Hardened number obfuscation (Pro) | ~900× per occurrence (roundtrip ~15ns → ~13.5µs/call); per-occurrence cost is heavy, so scope it off hot paths | stated honestly in its own cost note |

These illustrate the point the framework enforces: some carry almost no steady-state cost, one costs
~900× per occurrence, and in every case the decision to ship — and where to scope it — comes from
weighing that measured cost against a structured recovery-cost account, never from how intricate the
transform looks.

[AGENTS.md]: ../AGENTS.md
