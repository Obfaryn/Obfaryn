#!/usr/bin/env python3
"""Compose a feature's measured cost axis into one card, from existing benchmark result files.

The independent strength-evaluation framework (see docs/strength-evaluation.md) weighs a candidate
protection feature's *cost* against the *recovery cost* it imposes on an analyst. This script covers
only the cost axis, and only by *composition*: it reads the `results.json` files already written by
the performance tools under `scripts/performance/` and lays their numbers side by side as one
per-feature "cost card". It runs no benchmark and measures nothing itself; point it at files a prior
`run.py` / `virtualization.py` / `process.py` run produced for the feature under test.

It deliberately does **not** emit a single composite "strength" or "cost" score. The axes it reports
(steady-state latency, cold-start, allocation, output size, engine-process cost) are different
things measured by different tools on different workloads; collapsing them into one number would
invite exactly the "looks expensive, must be strong / looks cheap, must be weak" shortcut the
framework exists to prevent. Each number keeps its source tool and host/commit provenance, and any
axis with no backing file is reported as a gap rather than guessed.

The recovery-cost axis is not machine-measurable and is out of scope here: the card points at the
evaluation record (docs/experiments/) that carries it, and `strength-evaluation-check.py` is the
gate that a complete record exists before merge.
"""
import argparse
import json
import sys
from pathlib import Path

PROVENANCE_FIELDS = ('os', 'cpu', 'cpuCount', 'gitCommit', 'java', 'host')


def detect_tool(report):
  """Identify which performance script wrote a results.json, by its distinctive top-level keys."""
  if 'virtualOverOriginal' in report:
    return 'vm-dispatch'
  if 'ratios' in report and 'warmupTicks' in report:
    return 'tick-latency'
  if isinstance(report.get('medians'), dict) and 'maxRssKb' in report['medians']:
    return 'process-cost'
  raise ValueError(f"unrecognized results.json (keys: {sorted(report)[:8]}); expected output of "
                   "scripts/performance/run.py, virtualization.py or process.py")


def provenance(report):
  return {field: report[field] for field in PROVENANCE_FIELDS if field in report}


def _tick(report, case):
  """Normalized dimensions from run.py (synthetic tick workload)."""
  medians, ratios = report.get('medians', {}), report.get('ratios', {})
  if case not in medians:
    raise ValueError(f"case {case!r} not in tick-latency medians (have: {sorted(medians)})")
  case_ratio = ratios.get(case, {})
  base = medians.get('original', {})
  dims = {}
  if {'p50Ns', 'p95Ns', 'p99Ns'} <= set(case_ratio):
    dims['steadyStateLatencyRatio'] = {'p50': round(case_ratio['p50Ns'], 4),
                                       'p95': round(case_ratio['p95Ns'], 4),
                                       'p99': round(case_ratio['p99Ns'], 4),
                                       'source': 'tick-latency', 'case': case, 'baseline': 'original'}
  # coldNs ratio exists only in results written since cold was surfaced as a first-class axis
  # (schemaVersion 3+); older reports still carry coldNs per fork but no ratio, so it is a gap here.
  if 'coldNs' in case_ratio:
    dims['coldStartRatio'] = {'value': round(case_ratio['coldNs'], 4), 'source': 'tick-latency',
                              'case': case, 'baseline': 'original',
                              'note': 'first-call cost; --prelink-calls does not remove invokedynamic link/JIT cost'}
  if case in medians and 'allocatedBytesPerTick' in medians[case] and 'allocatedBytesPerTick' in base:
    here, orig = medians[case]['allocatedBytesPerTick'], base['allocatedBytesPerTick']
    if here >= 0 and orig >= 0:
      dims['allocationBytesDelta'] = {'value': round(here - orig, 3), 'unit': 'bytes/tick',
                                      'source': 'tick-latency', 'case': case, 'baseline': 'original'}
  size_ratios, size_bytes = report.get('sizeRatios', {}), report.get('sizeBytes', {})
  if case in size_ratios:
    dims['outputSizeRatio'] = {'value': size_ratios[case], 'source': 'tick-latency', 'case': case,
                               'baseline': 'original', 'bytes': size_bytes.get(case),
                               'baselineBytes': size_bytes.get('original')}
  return dims


def _vm(report, method):
  """Normalized dimensions from virtualization.py (interpreter-dispatch microbenchmark)."""
  ratios = report.get('virtualOverOriginal', {})
  medians = report.get('medians', {})
  if method not in ratios:
    raise ValueError(f"method {method!r} not in vm-dispatch ratios (have: {sorted(ratios)})")
  r = ratios[method]
  dims = {'steadyStateLatencyRatio': {'p50': round(r['p50Ns'], 4), 'p95': round(r['p95Ns'], 4),
                                      'p99': round(r['p99Ns'], 4), 'source': 'vm-dispatch',
                                      'case': method, 'baseline': 'original'}}
  pair = medians.get(method, {})
  virtual, original = pair.get('virtual', {}), pair.get('original', {})
  for key in ('coldNs',):
    if key in virtual and key in original and original[key]:
      dims['coldStartRatio'] = {'value': round(virtual[key] / original[key], 4), 'source': 'vm-dispatch',
                                'case': method, 'baseline': 'original'}
  for alloc_key in ('allocatedBytesPerCall', 'allocationBytesPerCall', 'allocBytesPerCall'):
    if alloc_key in virtual:
      dims['allocationBytesDelta'] = {'value': round(virtual[alloc_key] - original.get(alloc_key, 0), 3),
                                      'unit': 'bytes/call', 'source': 'vm-dispatch', 'case': method,
                                      'baseline': 'original'}
      break
  return dims


def _process(report):
  """Normalized dimensions from process.py (engine-process footprint, not output runtime)."""
  m = report.get('medians', {})
  cost = {k: m[k] for k in ('wallSeconds', 'userSeconds', 'maxRssKb', 'gcCount', 'gcPauseMillis',
                            'outputBytes') if k in m}
  cost['note'] = 'engine build-time footprint on a synthetic app, not the output JAR\'s runtime cost'
  cost['source'] = 'process-cost'
  return {'processCost': cost}


ALL_DIMENSIONS = ('steadyStateLatencyRatio', 'coldStartRatio', 'allocationBytesDelta',
                  'outputSizeRatio', 'processCost')


def build_card(feature, inputs, claim=None, record=None, tick_case='protected', vm_method='hot'):
  """inputs: list of (tool, report_dict) already loaded. Returns the composed cost card."""
  cost, sources = {}, []
  for tool, report, origin in inputs:
    sources.append({'tool': tool, 'file': origin, 'schemaVersion': report.get('schemaVersion'),
                    'provenance': provenance(report)})
    if tool == 'tick-latency':
      produced = _tick(report, tick_case)
    elif tool == 'vm-dispatch':
      produced = _vm(report, vm_method)
    elif tool == 'process-cost':
      produced = _process(report)
    else:  # pragma: no cover - detect_tool only returns the three handled above
      raise ValueError(f'unhandled tool {tool!r}')
    for dim, value in produced.items():
      # First source to provide a dimension wins; later ones are recorded as alternates so a
      # second measurement of the same axis is visible, never silently dropped or averaged.
      if dim in cost:
        cost[dim].setdefault('alternates', []).append(value)
      else:
        cost[dim] = value
  gaps = [dim for dim in ALL_DIMENSIONS if dim not in cost]
  return {'schemaVersion': 1, 'feature': feature, 'claim': claim, 'sources': sources, 'cost': cost,
          'recoveryCost': {'measured': False, 'record': record,
                           'note': 'analyst recovery cost is not machine-measured; see the evaluation '
                                   'record and docs/strength-evaluation.md'},
          'gaps': gaps}


def render_text(card):
  lines = [f"Cost card: {card['feature']}  (cost axis only; not a strength score)", '']
  if card.get('claim'):
    lines.append(f"Claim under test: {card['claim']}")
  cost = card['cost']
  def prov(entry):
    src = entry.get('source', '?')
    case = entry.get('case')
    return f"[{src}{'/' + case if case else ''}]"
  s = cost.get('steadyStateLatencyRatio')
  if s:
    lines.append(f"Steady-state latency vs {s['baseline']}: "
                 f"p50 {s['p50']}x  p95 {s['p95']}x  p99 {s['p99']}x  {prov(s)}")
  c = cost.get('coldStartRatio')
  if c:
    lines.append(f"Cold-start (first call) vs {c['baseline']}: {c['value']}x  {prov(c)}")
    if c.get('note'):
      lines.append(f"    note: {c['note']}")
  a = cost.get('allocationBytesDelta')
  if a:
    lines.append(f"Allocation delta vs {a['baseline']}: {a['value']} {a['unit']}  {prov(a)}")
  z = cost.get('outputSizeRatio')
  if z:
    extra = f" ({z['bytes']}B vs {z['baselineBytes']}B)" if z.get('bytes') and z.get('baselineBytes') else ''
    lines.append(f"Output size vs {z['baseline']}: {z['value']}x{extra}  {prov(z)}")
  p = cost.get('processCost')
  if p:
    lines.append(f"Engine process cost: wall {p.get('wallSeconds', '?')}s  "
                 f"peak RSS {p.get('maxRssKb', '?')}KB  GC {p.get('gcCount', '?')} "
                 f"({p.get('gcPauseMillis', '?')}ms)  [process-cost]")
    lines.append(f"    note: {p['note']}")
  if card['gaps']:
    lines.append('')
    lines.append('Unmeasured cost axes (no result file supplied): ' + ', '.join(card['gaps']))
  lines.append('')
  rc = card['recoveryCost']
  record = rc['record'] or '(none supplied)'
  lines.append(f"Recovery cost: not machine-measured. Evaluation record: {record}")
  lines.append("A low cost here does not by itself justify shipping, and a high cost does not by")
  lines.append("itself prove strength: pair this card with the recovery-cost axis in the record.")
  # Provenance footer so a card is always traceable to the machine/commit it came from.
  for src in card['sources']:
    pr = src['provenance']
    lines.append(f"  source {src['tool']} <- {src['file']} "
                 f"(commit {pr.get('gitCommit', '?')}, {pr.get('os', '?')})")
  return '\n'.join(lines) + '\n'


def load_inputs(paths):
  inputs = []
  for path in paths:
    report = json.loads(Path(path).read_text())
    inputs.append((detect_tool(report), report, str(path)))
  return inputs


def self_test():
  tick = {'schemaVersion': 3, 'os': 'Linux-x', 'cpu': 'TestCPU', 'cpuCount': 8, 'gitCommit': 'abc123',
          'java': 'openjdk 21', 'host': 'Linux-x', 'warmupTicks': 10000,
          'medians': {'original': {'coldNs': 1000, 'p50Ns': 100, 'p95Ns': 150, 'p99Ns': 200,
                                   'allocatedBytesPerTick': 0.0},
                      'protected': {'coldNs': 3000, 'p50Ns': 140, 'p95Ns': 210, 'p99Ns': 300,
                                    'allocatedBytesPerTick': 48.0}},
          'ratios': {'original': {'coldNs': 1.0, 'p50Ns': 1.0, 'p95Ns': 1.0, 'p99Ns': 1.0},
                     'protected': {'coldNs': 3.0, 'p50Ns': 1.4, 'p95Ns': 1.4, 'p99Ns': 1.5}},
          'sizeBytes': {'original': 1000, 'protected': 1600}, 'sizeRatios': {'original': 1.0, 'protected': 1.6}}
  vm = {'schemaVersion': 3, 'os': 'Linux-x', 'gitCommit': 'abc123', 'virtualOverOriginal':
        {'hot': {'p50Ns': 14.3, 'p95Ns': 15.0, 'p99Ns': 16.0}},
        'medians': {'hot': {'original': {'coldNs': 500, 'allocatedBytesPerCall': 0.0},
                            'virtual': {'coldNs': 2000, 'allocatedBytesPerCall': 40.0}}}}
  process = {'schemaVersion': 1, 'os': 'Linux-x', 'gitCommit': 'abc123',
             'medians': {'wallSeconds': 3.2, 'userSeconds': 9.1, 'maxRssKb': 376832, 'gcCount': 7,
                         'gcPauseMillis': 89.0, 'outputBytes': 631808}}
  assert detect_tool(tick) == 'tick-latency'
  assert detect_tool(vm) == 'vm-dispatch'
  assert detect_tool(process) == 'process-cost'
  card = build_card('demo', [('tick-latency', tick, 'tick.json'), ('process-cost', process, 'proc.json')],
                    claim='cheap on the hot path', record='docs/experiments/demo.md')
  s = card['cost']['steadyStateLatencyRatio']
  assert s['p50'] == 1.4 and s['case'] == 'protected', s
  assert card['cost']['coldStartRatio']['value'] == 3.0, card['cost']['coldStartRatio']
  assert card['cost']['allocationBytesDelta']['value'] == 48.0, card['cost']['allocationBytesDelta']
  assert card['cost']['outputSizeRatio']['value'] == 1.6, card['cost']['outputSizeRatio']
  assert 'processCost' in card['cost'] and card['cost']['processCost']['maxRssKb'] == 376832
  assert card['gaps'] == [], card['gaps']  # all five axes covered by tick + process
  # No composite score is ever produced.
  assert 'score' not in card and 'strength' not in card
  text = render_text(card)
  assert 'not a strength score' in text and 'p50 1.4x' in text and 'demo' in text, text
  assert 'does not by itself' in text
  # vm-dispatch source alone, with gaps reported honestly.
  vm_card = build_card('vm-demo', [('vm-dispatch', vm, 'vm.json')], vm_method='hot')
  assert vm_card['cost']['steadyStateLatencyRatio']['p50'] == 14.3
  assert vm_card['cost']['coldStartRatio']['value'] == 4.0, vm_card['cost']['coldStartRatio']
  assert 'outputSizeRatio' in vm_card['gaps'] and 'processCost' in vm_card['gaps'], vm_card['gaps']
  # An older tick report (schemaVersion 2, no cold ratio / sizes) degrades to gaps, not a crash.
  legacy = dict(tick)
  legacy['schemaVersion'] = 2
  legacy['ratios'] = {'original': {'p50Ns': 1.0, 'p95Ns': 1.0, 'p99Ns': 1.0},
                      'protected': {'p50Ns': 1.4, 'p95Ns': 1.4, 'p99Ns': 1.5}}
  legacy.pop('sizeBytes'); legacy.pop('sizeRatios')
  legacy_card = build_card('legacy', [('tick-latency', legacy, 'legacy.json')])
  assert 'coldStartRatio' in legacy_card['gaps'] and 'outputSizeRatio' in legacy_card['gaps']
  assert 'steadyStateLatencyRatio' in legacy_card['cost']
  # Two sources for one axis: second is kept as an alternate, never averaged away.
  both = build_card('both', [('tick-latency', tick, 't.json'), ('vm-dispatch', vm, 'v.json')])
  assert 'alternates' in both['cost']['steadyStateLatencyRatio'], both['cost']['steadyStateLatencyRatio']
  # Unknown file shape is rejected.
  try:
    detect_tool({'schemaVersion': 1, 'whatever': True})
    raise AssertionError('should reject unknown results.json')
  except ValueError:
    pass
  print('self-test OK')
  return 0


def main():
  parser = argparse.ArgumentParser(description=__doc__,
                                   formatter_class=argparse.RawDescriptionHelpFormatter)
  parser.add_argument('--feature', help='name of the feature under evaluation (card title)')
  parser.add_argument('--claim', help='the resistance/strength claim this feature makes, if any')
  parser.add_argument('--record', help='path to the feature\'s evaluation record (docs/experiments/...)')
  parser.add_argument('--results', type=Path, action='append', default=[],
                      help='a results.json from run.py / virtualization.py / process.py (repeatable)')
  parser.add_argument('--tick-case', default='protected',
                      help='which run.py case to read (original/protected/prepared/hotpath; default protected)')
  parser.add_argument('--vm-method', default='hot',
                      help='which virtualization.py method to read (hot/tiny/branch; default hot)')
  parser.add_argument('--json', type=Path, help='write the machine-readable card here')
  parser.add_argument('--self-test', action='store_true', help='run built-in checks and exit')
  args = parser.parse_args()
  if args.self_test:
    return self_test()
  if not args.feature:
    parser.error('--feature is required (or use --self-test)')
  if not args.results:
    parser.error('supply at least one --results file (or use --self-test)')
  inputs = load_inputs(args.results)
  card = build_card(args.feature, inputs, claim=args.claim, record=args.record,
                    tick_case=args.tick_case, vm_method=args.vm_method)
  if args.json:
    args.json.write_text(json.dumps(card, indent=2) + '\n')
  sys.stdout.write(render_text(card))
  return 0


if __name__ == '__main__':
  raise SystemExit(main())
