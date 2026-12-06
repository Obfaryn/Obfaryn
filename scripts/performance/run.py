#!/usr/bin/env python3
"""Repeatable synthetic tick regression benchmark; not a Paper server performance guarantee."""
import argparse
import json
import hashlib
import platform
import os
from pathlib import Path
import statistics
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import environment  # noqa: E402


def execute(args, log=None):
    result = subprocess.run(list(map(str, args)), cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if log: log.write_text(result.stdout)
    if result.returncode: raise RuntimeError(result.stdout[-8000:])
    return result.stdout


# Fields that are identical across forks by construction (a behavioural checksum, or a build-time
# site count), so the first fork's value is taken verbatim rather than median-ed.
FIRST_FORK_FIELDS = ('checksum', 'checksumBits', 'prelinkedSites')


def prelink_cost(medians):
    """Honest, derived view of what ``--prelink-calls`` costs and does, from the 'prepared' case.

    Prelink front-loads invokedynamic site resolution: it spends ``prelinkNs`` up front to resolve
    ``prelinkedSites`` constant call sites (bounded by site count, chunked by the generator), so the
    first real invocation pays less first-use link cost. It does NOT remove the link/JIT cost and has
    no measurable steady-state effect once a site is linked -- see docs/performance.md and
    docs/strength-evaluation.md. Returns None when the build carries no prelink data (no 'prepared'
    case, or zero sites), so the field is simply absent rather than implying a measurement."""
    prepared = medians.get('prepared')
    if not prepared or not prepared.get('prelinkedSites'):
        return None
    sites = prepared['prelinkedSites']
    original_cold = medians.get('original', {}).get('coldNs')
    protected_cold = medians.get('protected', {}).get('coldNs')
    return {
        'prelinkedSites': sites,
        'prelinkNs': prepared['prelinkNs'],
        'nsPerSite': round(prepared['prelinkNs'] / sites, 3),
        # First-call latency of the prelinked build against the same build without prelink and against
        # plain bytecode, as ratios to the plain original cold call. Prelink shifts link cost earlier;
        # a ratio below the 'protected' build's own cold ratio is front-loading, never elimination.
        'coldRatioVsOriginal': round(prepared['coldNs'] / original_cold, 4) if original_cold else None,
        'coldRatioVsProtected': round(prepared['coldNs'] / protected_cold, 4) if protected_cold else None,
        'note': 'Front-loaded, site-bounded link cost; does not remove first-use link/JIT cost or '
                'change steady-state latency.',
    }


def aggregate(results, sizeBytes):
    """Reduce per-fork samples to medians, ratios, output-size ratios and the prelink cost view.

    Pure (no JVM/Gradle), so --self-test can exercise it directly. ``results`` maps each case to its
    list of per-fork sample dicts; ``sizeBytes`` maps each case to its output JAR size."""
    medians = {key: {field: (values[0][field] if field in FIRST_FORK_FIELDS else statistics.median(v[field] for v in values))
                     for field in values[0]} for key, values in results.items()}
    if len({v['checksumBits'] for values in results.values() for v in values}) != 1:
        raise RuntimeError('Workload behavior changed')
    # coldNs is a build's first-call latency (one MethodHandle link + class init + app work, per
    # TickBenchmark); reported as its own ratio, not folded into the warm percentiles, because a
    # linked invokedynamic site's steady-state cost and its one-time cold-link cost are different
    # axes -- see docs/strength-evaluation.md and the --prelink-calls note in docs/performance.md.
    ratios = {key: {field: value[field] / medians['original'][field] for field in ['coldNs', 'p50Ns', 'p95Ns', 'p99Ns']}
              for key, value in medians.items()}
    # Output-size cost, measured on the same build as the latency numbers so size and speed travel
    # together for one feature. Each case's on-disk JAR bytes and its ratio to the original input.
    sizeRatios = {key: round(sizeBytes[key] / sizeBytes['original'], 4) for key in sizeBytes} if sizeBytes.get('original') else {}
    return medians, ratios, sizeRatios, prelink_cost(medians)


def self_test():
    """Check the aggregation (medians/ratios/size/prelink) without any JVM or Gradle build."""
    def sample(cold, p50, bits, prelink_ns=0, sites=0):
        return {'warmupActualTicks': 1, 'prelinkNs': prelink_ns, 'prelinkedSites': sites, 'coldNs': cold,
                'p50Ns': p50, 'p95Ns': p50 + 10, 'p99Ns': p50 + 20, 'maxNs': p50 + 50,
                'allocatedBytesPerTick': 0.0, 'checksum': 1.0, 'checksumBits': bits}
    results = {
        'original': [sample(1000, 100, 42), sample(1100, 120, 42)],
        'protected': [sample(3000, 140, 42), sample(3200, 160, 42)],
        'prepared': [sample(2000, 140, 42, prelink_ns=9000, sites=30), sample(2200, 160, 42, prelink_ns=9000, sites=30)],
    }
    sizeBytes = {'original': 1000, 'protected': 1600, 'prepared': 1650}
    medians, ratios, sizeRatios, prelink = aggregate(results, sizeBytes)
    assert medians['original']['coldNs'] == 1050 and medians['protected']['p50Ns'] == 150, medians
    assert medians['prepared']['prelinkedSites'] == 30, medians  # first-fork, not median-ed
    assert round(ratios['protected']['p50Ns'], 4) == round(150 / 110, 4), ratios
    assert sizeRatios['protected'] == 1.6, sizeRatios
    assert prelink['prelinkedSites'] == 30 and prelink['nsPerSite'] == 300.0, prelink
    assert prelink['coldRatioVsOriginal'] == round(2100 / 1050, 4), prelink
    assert prelink['coldRatioVsProtected'] == round(2100 / 3100, 4), prelink
    assert 'does not remove' in prelink['note']
    # No prelink block when the prepared case is absent or resolved zero sites.
    assert aggregate({k: v for k, v in results.items() if k != 'prepared'}, {'original': 1000})[3] is None
    # A behavioural divergence between builds is a hard failure, never a silent average.
    broken = {'original': [sample(1000, 100, 42)], 'protected': [sample(3000, 140, 99)]}
    try:
        aggregate(broken, {'original': 1000, 'protected': 1600})
        raise AssertionError('expected a behavior-change failure')
    except RuntimeError:
        pass
    print('self-test OK')
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--forks', type=int, default=3)
    parser.add_argument('--entities', type=int, default=1024)
    parser.add_argument('--warmup', type=int, default=10000)
    parser.add_argument('--ticks', type=int, default=50000)
    parser.add_argument('--warmup-ms', type=int, default=1000)
    parser.add_argument('--max-p99-ratio', type=float, help='Optional local performance gate, sensitive to host noise')
    parser.add_argument('--max-extra-bytes-per-tick', type=float, help='Optional local allocation gate')
    parser.add_argument('--max-size-ratio', type=float, help='Optional local output-size gate (protected/original JAR bytes)')
    parser.add_argument('--output', type=Path, default=ROOT/'build/performance')
    parser.add_argument('--self-test', action='store_true', help='check the aggregation without a JVM/Gradle build and exit')
    args = parser.parse_args()
    if args.self_test: raise SystemExit(self_test())
    if args.forks < 1 or args.entities < 1 or args.warmup < 1 or args.ticks < 100 or args.warmup_ms < 1: parser.error('Invalid sample sizes')
    out = args.output.resolve(); out.mkdir(parents=True, exist_ok=True)
    execute([ROOT/'gradlew', ':obfaryn-cli:installDist'], out/'tool-build.log')
    libs = sorted((ROOT/'obfaryn-cli/build/install/obfaryn/lib').glob('*.jar'))
    cli = os.pathsep.join(map(str, libs))
    classes = out/'classes'; classes.mkdir(exist_ok=True)
    execute(['javac', '--release', '8', '-d', classes, HERE/'TickWorkload.java'])
    original = out/'original.jar'
    with zipfile.ZipFile(original, 'w', zipfile.ZIP_DEFLATED) as jar:
        for file in sorted(classes.rglob('*.class')): jar.write(file, file.relative_to(classes))
    protected = out/'protected.jar'
    protection_command = ['java', '-Xmx1g', '-cp', cli, 'com.peco2282.obfaryn.cli.MainKt', original, '--output', protected,
             '--application-package', 'workload', '--keep', 'workload.**', '--platform', 'generic', '--protection', 'strong',
             '--lightweight-control-flow', '--call-indirection', '--integer-arithmetic', '--arithmetic-operations', '4',
             '--max-added-instructions', '256', '--max-growth-percent', '200', '--transformation-report', out/'methods.json',
             '--seed', '20261022', '--report', out/'summary.json']
    execute(protection_command, out/'obfuscate.log')
    prepared = out/'prepared.jar'
    prepared_command = list(protection_command)
    prepared_command[prepared_command.index('--output')+1] = prepared
    prepared_command[prepared_command.index('--transformation-report')+1] = out/'prepared-methods.json'
    prepared_command[prepared_command.index('--report')+1] = out/'prepared-summary.json'
    execute(prepared_command+['--prelink-calls'], out/'prepared-obfuscate.log')
    # A complete class-level HotPath is the explicit performance-preservation control group.
    hot_source = out/'hot-source/TickWorkload.java'; hot_source.parent.mkdir(exist_ok=True)
    hot_source.write_text((HERE/'TickWorkload.java').read_text().replace('public final class', '@com.peco2282.obfaryn.annotations.HotPath\npublic final class'))
    hot_classes = out/'hot-classes'; hot_classes.mkdir(exist_ok=True)
    execute(['javac', '--release', '8', '-cp', os.pathsep.join(map(str, libs)), '-d', hot_classes, hot_source], out/'hot-compile.log')
    hot_input = out/'hot-input.jar'
    with zipfile.ZipFile(hot_input, 'w', zipfile.ZIP_DEFLATED) as jar:
        for file in sorted(hot_classes.rglob('*.class')): jar.write(file, file.relative_to(hot_classes))
    hot = out/'hotpath.jar'
    execute(['java', '-cp', cli, 'com.peco2282.obfaryn.cli.MainKt', hot_input, '--output', hot,
             '--application-package', 'workload', '--keep', 'workload.**', '--protection', 'strong',
             '--call-indirection', '--integer-arithmetic', '--seed', '20261022'], out/'hot-obfuscate.log')
    cases = {'original': original, 'protected': protected, 'prepared': prepared, 'hotpath': hot}
    results = {key: [] for key in cases}
    for fork in range(args.forks):
        order = list(cases) if fork % 2 == 0 else list(reversed(cases))
        for key in order:
            raw = execute(['java', '-Xmx512m', HERE/'TickBenchmark.java', cases[key], args.entities, args.warmup, args.ticks, str(key == 'prepared').lower(), args.warmup_ms], out/f'{key}-{fork}.json')
            sample = json.loads(raw); results[key].append(sample)
            print(key, fork, sample, flush=True)
    sizeBytes = {key: cases[key].stat().st_size for key in cases}
    medians, ratios, sizeRatios, prelink = aggregate(results, sizeBytes)
    report = {'schemaVersion': 3, 'java': execute(['java', '-version']).strip(), 'host': platform.platform(),
              **environment.collect(ROOT),
              'workloadSha256': hashlib.sha256((HERE/'TickWorkload.java').read_bytes()).hexdigest(), 'synthetic': True, 'entities': args.entities, 'warmupTicks': args.warmup,
              'measuredTicks': args.ticks, 'minimumWarmupMs': args.warmup_ms, 'measurements': args.forks,
              'forks': results, 'medians': medians, 'ratios': ratios, 'sizeBytes': sizeBytes, 'sizeRatios': sizeRatios, 'prelink': prelink}
    (out/'results.json').write_text(json.dumps(report, indent=2)+'\n')
    print(json.dumps({'medians': medians, 'ratios': ratios, 'sizeBytes': sizeBytes, 'sizeRatios': sizeRatios, 'prelink': prelink}, indent=2))
    if args.max_p99_ratio is not None and ratios['protected']['p99Ns'] > args.max_p99_ratio: raise SystemExit('p99 regression gate failed')
    # Output-size regression gate (opt-in). Output size is far less host-sensitive than latency, so
    # this is a more reliable CI gate than the timing ones; it uses the size already measured above.
    if args.max_size_ratio is not None and sizeRatios.get('protected', 0) > args.max_size_ratio: raise SystemExit('output-size regression gate failed')
    if args.max_extra_bytes_per_tick is not None:
        if medians['original']['allocatedBytesPerTick'] < 0: raise SystemExit('Allocation measurement unavailable')
        if medians['protected']['allocatedBytesPerTick']-medians['original']['allocatedBytesPerTick'] > args.max_extra_bytes_per_tick:
            raise SystemExit('Allocation regression gate failed')


if __name__ == '__main__':
    main()
