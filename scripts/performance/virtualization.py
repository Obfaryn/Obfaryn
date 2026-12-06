#!/usr/bin/env python3
"""Interpreter-dispatch microbenchmark: a virtualized method vs. the original, isolated.

Both jars run through the obfuscation engine with every ordinary pass disabled; the only difference
is that the target method is virtualized in one and left as plain bytecode in the other. The timed
method runs a fixed, dispatch-heavy integer loop, so the measured delta reflects VM instruction
dispatch/decode cost, not invocation plumbing or unrelated transforms. Synthetic and host-sensitive,
like scripts/performance/run.py -- run it apart from builds/tests and treat small deltas as noise.
"""
import argparse
import hashlib
import json
import math
import os
import platform
import statistics
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import environment  # noqa: E402

FIXTURE = """
package bench;
public final class Workload {
  private Workload() {}
  // Dispatch-heavy, branch-containing integer loop; cost dominated by VM dispatch/decode.
  public static int hot(int seed) {
    int acc = seed;
    for (int i = 1; i <= 96; i++) {
      acc = acc * 1103515245 + 12345;
      acc ^= acc >>> 7;
      acc += (acc & 15) - (acc % 7);
      if ((acc & 1) == 0) acc -= i; else acc += i;
    }
    return acc;
  }
  // A few operations only; cost dominated by per-invocation plumbing, not dispatch.
  public static int tiny(int a) { return (a * 3 + 1) ^ (a >>> 1); }
  // Control-flow-heavy: data-dependent branches dominate, so the measured cost isolates how the VM
  // dispatches comparisons and jumps rather than arithmetic throughput (the `hot` profile). Pure
  // measurement -- the interpreter is unchanged; this only adds a third dispatch profile to report.
  public static int branch(int a) {
    int x = a, acc = 0;
    for (int i = 0; i < 48; i++) {
      if ((x & 1) == 0) acc += x; else acc -= (x >> 1);
      if (x % 3 == 0) acc ^= i; else if (x % 3 == 1) acc += i * 2; else acc -= i;
      x = x * 1103515245 + 12345;
    }
    return acc;
  }
}
"""

METHODS = ['hot', 'tiny', 'branch']


def execute(args, log=None):
  result = subprocess.run(list(map(str, args)), cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
  if log:
    log.write_text(result.stdout)
  if result.returncode:
    raise RuntimeError(result.stdout[-8000:])
  return result.stdout


def aggregate(results, methods):
  """Per-fork samples -> medians and virtual/original ratios. Pure (no JVM/Gradle), so --self-test
  exercises it directly. coldNs is included in the ratios alongside the warm percentiles: a
  virtualized method's first-call cost (interpreter classload + link) is a distinct axis from its
  steady-state dispatch cost, exactly as run.py separates cold from warm."""
  medians, ratios = {}, {}
  for method in methods:
    if len({v['checksum'] for values in results[method].values() for v in values}) != 1:
      raise RuntimeError(f'Workload behavior changed between original and virtualized output for {method}')
    medians[method] = {key: {field: (values[0][field] if field in ('checksum', 'sink') else statistics.median(v[field] for v in values))
                             for field in values[0]} for key, values in results[method].items()}
    ratios[method] = {field: medians[method]['virtual'][field] / medians[method]['original'][field]
                      for field in ['coldNs', 'p50Ns', 'p95Ns', 'p99Ns']}
  return medians, ratios


def class_entries(jar):
  """Number of .class entries in a jar -- a robust size proxy that does not depend on the engine's
  internal interpreter-class naming."""
  with zipfile.ZipFile(jar) as archive:
    return sum(1 for name in archive.namelist() if name.endswith('.class'))


def self_test():
  """Check the aggregation and the group-count arithmetic without any JVM or Gradle build."""
  def sample(cold, p50, checksum):
    return {'warmupActualCalls': 1, 'coldNs': cold, 'p50Ns': p50, 'p95Ns': p50 + 5, 'p99Ns': p50 + 9,
            'maxNs': p50 + 20, 'allocatedBytesPerCall': 40.0, 'checksum': checksum, 'sink': 7}
  results = {'hot': {'original': [sample(500, 10, 123), sample(540, 12, 123)],
                     'virtual': [sample(2000, 140, 123), sample(2200, 160, 123)]}}
  medians, ratios = aggregate(results, ['hot'])
  assert medians['hot']['original']['p50Ns'] == 11 and medians['hot']['virtual']['coldNs'] == 2100, medians
  assert ratios['hot']['p50Ns'] == 150 / 11, ratios
  assert ratios['hot']['coldNs'] == 2100 / 520, ratios  # cold is now a reported ratio, not dropped
  # The sweep records ceil(virtualizedMethods / groupSize) interpreter groups; with the 3-method
  # fixture, sizes 1/2/>=3 split into 3/2/1 groups (one specialized interpreter class per group).
  assert [math.ceil(len(METHODS) / g) for g in (1, 2, 3, 8)] == [3, 2, 1, 1]
  broken = {'hot': {'original': [sample(500, 10, 1)], 'virtual': [sample(2000, 140, 2)]}}
  try:
    aggregate(broken, ['hot'])
    raise AssertionError('expected a behavior-change failure')
  except RuntimeError:
    pass
  print('self-test OK')
  return 0


def main():
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument('--forks', type=int, default=3)
  parser.add_argument('--warmup', type=int, default=200000)
  parser.add_argument('--measured', type=int, default=200000)
  parser.add_argument('--warmup-ms', type=int, default=1500)
  parser.add_argument('--max-p99-ratio', type=float, help='Optional local gate (virtual/original p99); host-sensitive')
  parser.add_argument('--runtime-group-size', type=int, action='append', default=[], metavar='N',
                      help='Also measure a virtual build with --virtualization-runtime-group-size N '
                           '(repeatable, sweeps the knob). ceil(methods/N) interpreter groups are '
                           'generated; reports output size, added runtime classes, cold and warm cost '
                           'per group size. Default run uses the engine default group size.')
  parser.add_argument('--output', type=Path, default=ROOT / 'build/performance-vm')
  parser.add_argument('--self-test', action='store_true', help='check the aggregation without a JVM/Gradle build and exit')
  args = parser.parse_args()
  if args.self_test:
    raise SystemExit(self_test())
  if args.forks < 1 or args.warmup < 1 or args.measured < 100 or args.warmup_ms < 1:
    parser.error('Invalid sample sizes')
  if any(g < 1 for g in args.runtime_group_size):
    parser.error('--runtime-group-size must be positive')
  out = args.output.resolve()
  out.mkdir(parents=True, exist_ok=True)

  execute([ROOT / 'gradlew', ':obfaryn-cli:installDist'], out / 'tool-build.log')
  libs = sorted((ROOT / 'obfaryn-cli/build/install/obfaryn/lib').glob('*.jar'))
  cli = os.pathsep.join(map(str, libs))

  classes = out / 'classes'
  classes.mkdir(exist_ok=True)
  source = out / 'bench/Workload.java'
  source.parent.mkdir(exist_ok=True)
  source.write_text(FIXTURE)
  execute(['javac', '--release', '8', '-d', classes, source])
  compiled = out / 'compiled.jar'
  with zipfile.ZipFile(compiled, 'w', zipfile.ZIP_DEFLATED) as jar:
    for file in sorted(classes.rglob('*.class')):
      jar.write(file, file.relative_to(classes))

  # Every ordinary pass off in both runs; the sole difference is virtualization of hot.
  off = ['--protection', 'standard', '--control-flow-mode', 'none',
         '--no-string-encryption', '--no-number-obfuscation', '--no-string-constant-fields',
         '--no-number-constant-fields', '--no-rename', '--keep', 'bench.**',
         '--application-package', 'bench', '--seed', '20261109']

  def obfuscate(name, extra):
    output = out / f'{name}.jar'
    execute(['java', '-cp', cli, 'com.peco2282.obfaryn.cli.MainKt', compiled, '--output', output,
             '--verify-output'] + off + extra, out / f'{name}-obfuscate.log')
    return output

  jars = {
    'original': obfuscate('original', []),
    'virtual': obfuscate('virtual', ['--virtualize-method', r'bench/Workload\.(hot|tiny|branch)\(I\)I']),
  }

  # results[method][jar] = [per-fork samples]
  results = {method: {key: [] for key in jars} for method in METHODS}
  for fork in range(args.forks):
    order = list(jars) if fork % 2 == 0 else list(reversed(jars))
    for method in METHODS:
      for key in order:
        raw = execute(['java', '-Xmx512m', HERE / 'VmBenchmark.java', jars[key],
                       args.warmup, args.measured, args.warmup_ms, method], out / f'{method}-{key}-{fork}.json')
        sample = json.loads(raw)
        results[method][key].append(sample)
        print(method, key, fork, sample, flush=True)

  medians, ratios = aggregate(results, METHODS)

  # Optional runtimeGroupSize sweep. The knob chunks virtualized methods into ceil(methods/N)
  # specialized interpreter classes (VirtualizationTransformer), so a smaller N yields more, smaller
  # interpreter classes. This isolates its structural cost -- output size, added runtime classes, and
  # first-call (interpreter classload) cost -- while steady-state dispatch should stay ~flat across
  # sizes; the baseline `original` is reused unchanged since group size cannot affect it.
  group_sweep = []
  for group_size in args.runtime_group_size:
    jar = obfuscate(f'virtual-g{group_size}',
                    ['--virtualize-method', r'bench/Workload\.(hot|tiny|branch)\(I\)I',
                     '--virtualization-runtime-group-size', group_size])
    variant = {method: {'original': results[method]['original'], 'virtual': []} for method in METHODS}
    for fork in range(args.forks):
      for method in METHODS:
        raw = execute(['java', '-Xmx512m', HERE / 'VmBenchmark.java', jar,
                       args.warmup, args.measured, args.warmup_ms, method], out / f'{method}-g{group_size}-{fork}.json')
        variant[method]['virtual'].append(json.loads(raw))
    vmedians, vratios = aggregate(variant, METHODS)
    group_sweep.append({'runtimeGroupSize': group_size, 'interpreterGroups': math.ceil(len(METHODS) / group_size),
                        'sizeBytes': jar.stat().st_size,
                        'addedRuntimeClasses': class_entries(jar) - class_entries(jars['original']),
                        'virtualOverOriginal': vratios,
                        'medians': {method: vmedians[method]['virtual'] for method in METHODS}})

  sizeBytes = {key: jars[key].stat().st_size for key in jars}
  report = {'schemaVersion': 3, 'java': execute(['java', '-version']).strip(), 'host': platform.platform(),
            **environment.collect(ROOT),
            'fixtureSha256': hashlib.sha256(FIXTURE.encode()).hexdigest(), 'synthetic': True, 'methods': METHODS,
            'warmupCalls': args.warmup, 'measuredCalls': args.measured, 'minimumWarmupMs': args.warmup_ms,
            'measurements': args.forks, 'forks': results, 'medians': medians, 'virtualOverOriginal': ratios,
            'sizeBytes': sizeBytes, 'addedRuntimeClasses': class_entries(jars['virtual']) - class_entries(jars['original']),
            'groupSizeSweep': group_sweep}
  (out / 'results.json').write_text(json.dumps(report, indent=2) + '\n')
  print(json.dumps({'medians': medians, 'virtualOverOriginal': ratios, 'sizeBytes': sizeBytes,
                    'groupSizeSweep': group_sweep}, indent=2))

  if args.max_p99_ratio is not None and ratios['hot']['p99Ns'] > args.max_p99_ratio:
    raise SystemExit('virtualized p99 dispatch gate failed')


if __name__ == '__main__':
  main()
