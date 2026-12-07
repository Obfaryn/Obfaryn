#!/usr/bin/env python3
"""Output-size regression gate: deterministic, no timing, suitable for CI.

Builds the synthetic tick workload, protects it with the same options as ``run.py`` (fixed seed) and compares the
uncompressed class bytes of each output against ``size-baseline.json``. Uncompressed entry sizes are used instead of
JAR file size so the result does not depend on the zlib build. A case regresses when it grows beyond
``--max-size-regression`` (default +2%); shrinking is reported but never fails. After an intended change, rerun with
``--update`` and commit the new baseline in the same change. Not a statement about other workloads."""
import argparse
import json
import os
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import run  # noqa: E402

ROOT = run.ROOT
BASELINE = HERE / 'size-baseline.json'


def class_bytes(jar):
  with zipfile.ZipFile(jar) as z:
    return sum(i.file_size for i in z.infolist() if i.filename.endswith('.class'))


def compare(baseline, current, limit):
  rows = []
  for key in sorted(set(baseline) | set(current)):
    b, c = baseline.get(key), current.get(key)
    if b is None or c is None:
      rows.append((key, b, c, None, 'missing'))
      continue
    change = (c - b) / b if b else 0.0
    rows.append((key, b, c, change, 'regression' if change > limit else 'ok'))
  return rows


def self_test():
  rows = {r[0]: r[4] for r in compare({'a': 1000, 'b': 1000, 'c': 1000}, {'a': 1019, 'b': 1021, 'c': 900, 'd': 5}, 0.02)}
  assert rows == {'a': 'ok', 'b': 'regression', 'c': 'ok', 'd': 'missing'}, rows
  print('self-test OK')


def measure(out):
  out.mkdir(parents=True, exist_ok=True)
  run.execute([ROOT / 'gradlew', ':obfaryn-cli:installDist'], out / 'tool-build.log')
  libs = sorted((ROOT / 'obfaryn-cli/build/install/obfaryn/lib').glob('*.jar'))
  cli = os.pathsep.join(map(str, libs))
  classes = out / 'classes'
  classes.mkdir(exist_ok=True)
  run.execute(['javac', '--release', '8', '-d', classes, HERE / 'TickWorkload.java'])
  original = out / 'original.jar'
  with zipfile.ZipFile(original, 'w', zipfile.ZIP_DEFLATED) as jar:
    for file in sorted(classes.rglob('*.class')): jar.write(file, file.relative_to(classes))
  command = ['java', '-Xmx1g', '-cp', cli, 'com.peco2282.obfaryn.cli.MainKt', original, '--application-package', 'workload',
             '--keep', 'workload.**', '--platform', 'generic', '--protection', 'strong', '--lightweight-control-flow',
             '--call-indirection', '--integer-arithmetic', '--arithmetic-operations', '4', '--max-added-instructions', '256',
             '--max-growth-percent', '200', '--seed', '20261022']
  sizes = {'original': class_bytes(original)}
  for name, extra in (('protected', []), ('prepared', ['--prelink-calls'])):
    jar = out / f'{name}.jar'
    run.execute(command + ['--output', jar, '--report', out / f'{name}-summary.json'] + extra, out / f'{name}.log')
    sizes[name] = class_bytes(jar)
  return sizes


def main():
  p = argparse.ArgumentParser(description=__doc__)
  p.add_argument('--max-size-regression', type=float, default=0.02)
  p.add_argument('--update', action='store_true', help='rewrite size-baseline.json from this run')
  p.add_argument('--output', type=Path, default=ROOT / 'build/size-gate')
  p.add_argument('--self-test', action='store_true')
  a = p.parse_args()
  if a.self_test: return self_test()
  sizes = measure(a.output.resolve())
  if a.update:
    BASELINE.write_text(json.dumps({'classBytes': sizes}, indent=2) + '\n')
    print('baseline updated:', sizes)
    return
  rows = compare(json.loads(BASELINE.read_text())['classBytes'], sizes, a.max_size_regression)
  for k, b, c, ch, st in rows:
    print(f'{k:10} baseline={b} current={c} change={"n/a" if ch is None else f"{ch:+.2%}"} {st}')
  if any(r[4] != 'ok' for r in rows): raise SystemExit('output-size regression gate failed (intended? rerun with --update)')


if __name__ == '__main__':
  main()
