#!/usr/bin/env python3
"""Steady-state per-call cost of string/number encryption, against plain and a @HotPath control.

Each measured bench.Crypto method returns a single literal, so the warm per-call delta reflects the
decode work string/number obfuscation does on every call (it is not cached), isolated from control
flow, renaming and constant-field extraction, which are disabled in both jars. Three variants are
compared: `plain` (encryption off), `encrypted` (string + number obfuscation on), and `hotpath` (the
class annotated @HotPath, the supported way to keep a latency-critical method out of body
obfuscation -- the control group that should track `plain`). Synthetic and host-sensitive like the
sibling scripts; run it apart from builds/tests and treat small deltas as noise.
"""
import argparse
import hashlib
import json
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

PACKAGE = "package bench;"
BODY = """
public final class Crypto {
  private Crypto() {}
  // A long string literal, so the per-call Base64-decode + XOR cost when encrypted is measurable.
  public static String text() { return "the-quick-brown-fox-jumps-over-the-lazy-dog-0123456789-abcdef"; }
  // An int literal, transformed by number obfuscation into an arithmetic decode when encrypted.
  public static int number() { return 1234567; }
}
"""
FIXTURE = PACKAGE + "\n" + BODY
HOTPATH_FIXTURE = PACKAGE + "\n@com.peco2282.obfaryn.annotations.HotPath" + BODY

METHODS = ['text', 'number']


def execute(args, log=None):
  result = subprocess.run(list(map(str, args)), cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
  if log:
    log.write_text(result.stdout)
  if result.returncode:
    raise RuntimeError(result.stdout[-8000:])
  return result.stdout


def aggregate(results, methods, baseline='plain'):
  """Per-fork samples -> medians and each variant's ratio to the plain build. Pure (no JVM/Gradle),
  so --self-test exercises it directly. coldNs is included in the ratios alongside the warm
  percentiles: the first call's cost (classload + first decode) is a distinct axis from steady state."""
  medians, ratios = {}, {}
  for method in methods:
    if len({v['checksum'] for values in results[method].values() for v in values}) != 1:
      raise RuntimeError(f'Workload behavior changed between plain and encrypted output for {method}')
    medians[method] = {key: {field: (values[0][field] if field in ('checksum', 'sink') else statistics.median(v[field] for v in values))
                             for field in values[0]} for key, values in results[method].items()}
    ratios[method] = {key: {field: medians[method][key][field] / medians[method][baseline][field]
                            for field in ['coldNs', 'p50Ns', 'p95Ns', 'p99Ns']}
                      for key in medians[method] if key != baseline}
  return medians, ratios


def self_test():
  """Check the aggregation without any JVM or Gradle build."""
  def sample(cold, p50, checksum):
    return {'warmupActualCalls': 1, 'coldNs': cold, 'p50Ns': p50, 'p95Ns': p50 + 5, 'p99Ns': p50 + 9,
            'maxNs': p50 + 20, 'allocatedBytesPerCall': 40.0, 'checksum': checksum, 'sink': 7}
  results = {'text': {
    'plain': [sample(500, 10, 123), sample(540, 12, 123)],
    'encrypted': [sample(3000, 300, 123), sample(3200, 320, 123)],
    'hotpath': [sample(520, 11, 123), sample(560, 13, 123)],
  }}
  medians, ratios = aggregate(results, ['text'])
  assert medians['text']['plain']['p50Ns'] == 11, medians
  assert ratios['text']['encrypted']['p50Ns'] == 310 / 11, ratios     # heavy per-call decode cost
  assert ratios['text']['encrypted']['coldNs'] == 3100 / 520, ratios  # cold is a reported ratio
  assert abs(ratios['text']['hotpath']['p50Ns'] - 12 / 11) < 1e-9, ratios  # control group tracks plain
  assert 'plain' not in ratios['text']  # the baseline is not divided by itself
  broken = {'text': {'plain': [sample(500, 10, 1)], 'encrypted': [sample(3000, 300, 2)]}}
  try:
    aggregate(broken, ['text'])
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
  parser.add_argument('--max-p99-ratio', type=float, help='Optional local gate (encrypted/plain p99 on text); host-sensitive')
  parser.add_argument('--output', type=Path, default=ROOT / 'build/performance-encryption')
  parser.add_argument('--self-test', action='store_true', help='check the aggregation without a JVM/Gradle build and exit')
  args = parser.parse_args()
  if args.self_test:
    raise SystemExit(self_test())
  if args.forks < 1 or args.warmup < 1 or args.measured < 100 or args.warmup_ms < 1:
    parser.error('Invalid sample sizes')
  out = args.output.resolve()
  out.mkdir(parents=True, exist_ok=True)

  execute([ROOT / 'gradlew', ':obfaryn-cli:installDist'], out / 'tool-build.log')
  libs = sorted((ROOT / 'obfaryn-cli/build/install/obfaryn/lib').glob('*.jar'))
  cli = os.pathsep.join(map(str, libs))

  def compile_jar(name, source):
    classes = out / f'{name}-classes'
    classes.mkdir(exist_ok=True)
    src = out / f'{name}-src/bench/Crypto.java'
    src.parent.mkdir(parents=True, exist_ok=True)
    src.write_text(source)
    execute(['javac', '--release', '8', '-cp', cli, '-d', classes, src], out / f'{name}-compile.log')
    jar = out / f'{name}-input.jar'
    with zipfile.ZipFile(jar, 'w', zipfile.ZIP_DEFLATED) as archive:
      for file in sorted(classes.rglob('*.class')):
        archive.write(file, file.relative_to(classes))
    return jar

  plain_input = compile_jar('plain', FIXTURE)
  hot_input = compile_jar('hot', HOTPATH_FIXTURE)

  # Everything but string/number encryption is off in every variant, so the delta isolates decode.
  common = ['--protection', 'standard', '--control-flow-mode', 'none', '--no-rename',
            '--no-string-constant-fields', '--no-number-constant-fields',
            '--keep', 'bench.**', '--application-package', 'bench', '--seed', '20261206']

  def obfuscate(name, source_jar, extra):
    output = out / f'{name}.jar'
    execute(['java', '-cp', cli, 'com.peco2282.obfaryn.cli.MainKt', source_jar, '--output', output,
             '--verify-output'] + common + extra, out / f'{name}-obfuscate.log')
    return output

  jars = {
    'plain': obfuscate('plain', plain_input, ['--no-string-encryption', '--no-number-obfuscation']),
    'encrypted': obfuscate('encrypted', plain_input, []),           # string + number obfuscation on
    'hotpath': obfuscate('hotpath', hot_input, []),                 # @HotPath suppresses body obfuscation
  }

  results = {method: {key: [] for key in jars} for method in METHODS}
  for fork in range(args.forks):
    order = list(jars) if fork % 2 == 0 else list(reversed(jars))
    for method in METHODS:
      for key in order:
        raw = execute(['java', '-Xmx512m', HERE / 'EncryptionBenchmark.java', jars[key],
                       args.warmup, args.measured, args.warmup_ms, method], out / f'{method}-{key}-{fork}.json')
        results[method][key].append(json.loads(raw))
        print(method, key, fork, results[method][key][-1], flush=True)

  medians, ratios = aggregate(results, METHODS)
  sizeBytes = {key: jars[key].stat().st_size for key in jars}
  report = {'schemaVersion': 3, 'java': execute(['java', '-version']).strip(), 'host': platform.platform(),
            **environment.collect(ROOT),
            'fixtureSha256': hashlib.sha256(FIXTURE.encode()).hexdigest(), 'synthetic': True, 'methods': METHODS,
            'warmupCalls': args.warmup, 'measuredCalls': args.measured, 'minimumWarmupMs': args.warmup_ms,
            'measurements': args.forks, 'forks': results, 'medians': medians, 'encryptedOverPlain': ratios,
            'sizeBytes': sizeBytes}
  (out / 'results.json').write_text(json.dumps(report, indent=2) + '\n')
  print(json.dumps({'medians': medians, 'encryptedOverPlain': ratios, 'sizeBytes': sizeBytes}, indent=2))

  if args.max_p99_ratio is not None and ratios['text']['encrypted']['p99Ns'] > args.max_p99_ratio:
    raise SystemExit('encrypted p99 steady-state gate failed')


if __name__ == '__main__':
  main()
