#!/usr/bin/env python3
"""Compare two benchmark `results.json` files of the same kind and flag regressions.

The synthetic benchmarks (`run.py`, `virtualization.py`, `encryption.py`) each gate on a ratio inside
one run. That cannot see a slow drift across commits. This compares a saved baseline against a new
run, using only the quantities that are meaningful across runs:

* host-normalized **ratios** (`ratios`, `virtualOverOriginal`, `encryptedOverPlain`): each already
  divides the variant by its own control measured in the same run, which cancels most host-speed
  difference. Absolute nanoseconds are never compared;
* deterministic **sizes** (`sizeBytes`, `addedRuntimeClasses`, `sizeRatios`).

A leaf regresses when `current / baseline - 1` exceeds its tolerance: `--max-regression` for warm
ratios, `--max-cold-regression` for `coldNs` ratios (first-call timing is far noisier) and
`--max-size-regression` for sizes. Improvements are reported, never failed. Exit status: 0 no
regression, 1 regression, 2 the files are not comparable (different benchmark, schema or fixture).

Differences in Java version, OS, CPU or CPU count do not make the files incomparable, but they are
printed as a warning, because ratios cancel host speed only partly: treat a borderline result across
different environments as inconclusive. Run it on a quiet host; on a shared runner the warm-ratio
tolerance has to be loose. Archive each run's `results.json` (CI already uploads them as artifacts)
to have a baseline to compare with.

Usage:
  scripts/performance/compare.py BASELINE.json CURRENT.json [--max-regression 0.25]
      [--max-cold-regression 1.0] [--max-size-regression 0.02] [--json]
  scripts/performance/compare.py --self-test
"""
import argparse
import json
import sys

RATIO_KEYS = ('ratios', 'virtualOverOriginal', 'encryptedOverPlain')
SIZE_KEYS = ('sizeBytes', 'addedRuntimeClasses', 'sizeRatios')
FIXTURE_KEYS = ('fixtureSha256', 'workloadSha256')
ENVIRONMENT_KEYS = ('java', 'os', 'cpu', 'cpuCount')


def flatten(prefix, value, out):
  """Collect numeric leaves of a nested dict as `{'a.b.c': number}`."""
  if isinstance(value, dict):
    for key, child in value.items():
      flatten(f'{prefix}.{key}' if prefix else str(key), child, out)
  elif isinstance(value, (int, float)) and not isinstance(value, bool):
    out[prefix] = float(value)


def leaves(result):
  """Return `(kind, path -> value)` for every comparable leaf in a results document."""
  found = {}
  for key in RATIO_KEYS + SIZE_KEYS:
    if key in result:
      flatten(key, result[key], found)
  return found


def kind_of(path):
  head = path.split('.', 1)[0]
  if head in SIZE_KEYS:
    return 'size'
  return 'cold' if path.endswith('.coldNs') else 'warm'


def not_comparable(base, current):
  """A reason the two documents must not be compared, or None."""
  if base.get('schemaVersion') != current.get('schemaVersion'):
    return f"schemaVersion differs ({base.get('schemaVersion')} vs {current.get('schemaVersion')})"
  for key in FIXTURE_KEYS:
    if base.get(key) != current.get(key):
      return f'{key} differs: the benchmarks measured different workloads'
  if not (set(leaves(base)) & set(leaves(current))):
    return 'no comparable ratio or size entries in common (different benchmarks?)'
  return None


def environment_differences(base, current):
  return [key for key in ENVIRONMENT_KEYS if base.get(key) != current.get(key)]


def compare(base, current, max_regression, max_cold_regression, max_size_regression):
  """Return a list of rows `{path, kind, baseline, current, change, status}`, sorted by path."""
  limits = {'warm': max_regression, 'cold': max_cold_regression, 'size': max_size_regression}
  before, after = leaves(base), leaves(current)
  rows = []
  for path in sorted(set(before) & set(after)):
    old, new = before[path], after[path]
    if old == 0:
      change = 0.0 if new == 0 else float('inf')
    else:
      change = new / old - 1.0
    kind = kind_of(path)
    status = 'regression' if change > limits[kind] else 'improved' if change < -limits[kind] else 'ok'
    rows.append({'path': path, 'kind': kind, 'baseline': old, 'current': new,
                 'change': change, 'status': status})
  return rows


def render(rows):
  lines = [f"{'status':<11} {'change':>9}  {'baseline':>14} {'current':>14}  path"]
  for row in rows:
    if row['status'] == 'ok':
      continue
    lines.append(f"{row['status']:<11} {row['change']:>+8.1%}  {row['baseline']:>14.4g} "
                 f"{row['current']:>14.4g}  {row['path']}")
  if len(lines) == 1:
    lines.append('(no change beyond tolerance)')
  return '\n'.join(lines)


def run(args):
  with open(args.baseline, encoding='utf-8') as f:
    base = json.load(f)
  with open(args.current, encoding='utf-8') as f:
    current = json.load(f)
  reason = not_comparable(base, current)
  if reason:
    print(f'not comparable: {reason}', file=sys.stderr)
    return 2
  differing = environment_differences(base, current)
  if differing:
    print(f"warning: environment differs ({', '.join(differing)}); ratios cancel host speed only "
          'partly, so treat a borderline result as inconclusive', file=sys.stderr)
  rows = compare(base, current, args.max_regression, args.max_cold_regression, args.max_size_regression)
  regressions = [row for row in rows if row['status'] == 'regression']
  if args.json:
    print(json.dumps({'baselineCommit': base.get('gitCommit'), 'currentCommit': current.get('gitCommit'),
                      'environmentDiffers': differing, 'rows': rows}, indent=2))
  else:
    print(f"baseline {base.get('gitCommit')} -> current {current.get('gitCommit')}")
    print(render(rows))
  return 1 if regressions else 0


def self_test():
  def doc(p99, cold, size, fixture='f1', schema=3):
    return {'schemaVersion': schema, 'fixtureSha256': fixture,
            'virtualOverOriginal': {'hot': {'p99Ns': p99, 'coldNs': cold}}, 'sizeBytes': {'virtual': size}}
  base = doc(10.0, 8.0, 1000)
  assert compare(base, base, 0.25, 1.0, 0.02) == [
    {'path': 'sizeBytes.virtual', 'kind': 'size', 'baseline': 1000.0, 'current': 1000.0, 'change': 0.0, 'status': 'ok'},
    {'path': 'virtualOverOriginal.hot.coldNs', 'kind': 'cold', 'baseline': 8.0, 'current': 8.0, 'change': 0.0, 'status': 'ok'},
    {'path': 'virtualOverOriginal.hot.p99Ns', 'kind': 'warm', 'baseline': 10.0, 'current': 10.0, 'change': 0.0, 'status': 'ok'},
  ]
  by_path = lambda rows: {row['path']: row['status'] for row in rows}
  worse = by_path(compare(base, doc(13.0, 8.0, 1000), 0.25, 1.0, 0.02))
  assert worse['virtualOverOriginal.hot.p99Ns'] == 'regression', worse
  within = by_path(compare(base, doc(12.0, 8.0, 1000), 0.25, 1.0, 0.02))
  assert within['virtualOverOriginal.hot.p99Ns'] == 'ok', within
  # cold tolerance is separate and looser; size tolerance is tighter
  assert by_path(compare(base, doc(10.0, 14.0, 1000), 0.25, 1.0, 0.02))['virtualOverOriginal.hot.coldNs'] == 'ok'
  assert by_path(compare(base, doc(10.0, 17.0, 1000), 0.25, 1.0, 0.02))['virtualOverOriginal.hot.coldNs'] == 'regression'
  assert by_path(compare(base, doc(10.0, 8.0, 1030), 0.25, 1.0, 0.02))['sizeBytes.virtual'] == 'regression'
  assert by_path(compare(base, doc(5.0, 8.0, 1000), 0.25, 1.0, 0.02))['virtualOverOriginal.hot.p99Ns'] == 'improved'
  assert not_comparable(base, doc(10.0, 8.0, 1000, fixture='f2')) is not None
  assert not_comparable(base, doc(10.0, 8.0, 1000, schema=2)) is not None
  assert not_comparable(base, {'schemaVersion': 3, 'fixtureSha256': 'f1', 'ratios': {'x': {'p50Ns': 1}}}) is not None
  assert not_comparable(base, doc(11.0, 9.0, 1001)) is None
  assert environment_differences({'java': 'a', 'cpuCount': 4}, {'java': 'b', 'cpuCount': 4}) == ['java']
  print('self-test OK')
  return 0


def main():
  parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
  parser.add_argument('baseline', nargs='?')
  parser.add_argument('current', nargs='?')
  parser.add_argument('--max-regression', type=float, default=0.25,
                      help='allowed relative increase of a warm ratio (default 0.25 = +25%%)')
  parser.add_argument('--max-cold-regression', type=float, default=1.0,
                      help='allowed relative increase of a coldNs ratio (default 1.0 = +100%%)')
  parser.add_argument('--max-size-regression', type=float, default=0.02,
                      help='allowed relative increase of a size (default 0.02 = +2%%)')
  parser.add_argument('--json', action='store_true')
  parser.add_argument('--self-test', action='store_true')
  args = parser.parse_args()
  if args.self_test:
    return self_test()
  if not (args.baseline and args.current):
    parser.error('BASELINE and CURRENT are required')
  return run(args)


if __name__ == '__main__':
  sys.exit(main())
