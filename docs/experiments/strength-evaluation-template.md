# <feature> strength evaluation (template)

Copy this file to `docs/experiments/<feature>-evaluation.md` and fill every `TODO`. Keep the
`<!-- eval:... -->` markers: they are language-neutral and are what
[`scripts/strength-evaluation-check.py`](../../scripts/strength-evaluation-check.py) checks for
completeness. Delete this paragraph. See [strength-evaluation.md](../strength-evaluation.md) for the
method and the gate.

## Feature and claim

<!-- eval:feature-and-claim -->
TODO — what the feature does, and the precise strength/resistance claim it makes (e.g. "raises the
recovery cost of arithmetic-heavy methods"; or "cosmetic only, makes no resistance claim").

## Claim strength

<!-- eval:claim-strength -->
TODO — one of: `informational`, `moderate`, `strong`. A `strong` claim additionally requires a
filled blind-recovery section below.

## Target and control

<!-- eval:target-and-control -->
TODO — the exact methods/units under test and the control they are compared against (same build with
the feature disabled is the usual control). Note any methods excluded from selection and why.

## Cost axis (measured)

<!-- eval:cost-axis -->
TODO — the measured cost, with provenance. Run the matching `scripts/performance/` tool(s) and
compose the card:

```bash
python3 scripts/strength-cost-card.py --feature <feature> --record docs/experiments/<feature>-evaluation.md \
  --results build/performance/results.json
```

Record steady-state latency ratio, cold-start ratio, allocation delta, output-size ratio and (if
relevant) engine-process cost, each with its source tool and host/commit. State any axis you did not
measure as an explicit gap, not as zero.

## Recovery cost (structured, honest)

<!-- eval:recovery-cost -->
TODO — the structured recovery-cost account. Include:

- the **pre-registered behavioral-readability rubric**: the observable behaviors of each target
  (conditions, return values, state side-effects), fixed before evaluation, and the recovered rate
  (`N/N items`, `M/M methods`);
- a **structured description** of the analyst steps the feature forced and **what survives** in the
  JAR;
- the **explicit "not scored" list**: analyst wall-clock/workload, original names and intent, and
  generalization are not part of the rate.

Do **not** invent an attacker wall-clock/cost benchmark.

## Blind recovery (required only for a `strong` claim)

<!-- eval:blind-recovery -->
TODO (required if claim strength is `strong`; otherwise write "N/A — claim is not strong") — a blind
JAR-only manual recovery: a separate evaluator given only the output JAR, with no names, mapping,
source, test conditions, or other evaluators' results. Record the protocol and the recovered rate.

## Decision

<!-- eval:decision -->
TODO — ship / don't ship / ship with scope guidance, grounded in both axes above (cost weighed
against recovery cost), not in how complex the transform looks. State honest limitations (what the
evaluation did not establish).
