#!/usr/bin/env python3
"""Decompiler-resilience measurement: recompile-recovery delta across structured decompilers.

This is a reusable companion to `analyze-recoverable-structure.py`. Where that script measures
what the JDK's own `javap` can read back (decompiler-independent), this one runs an output JAR
through actual *structured* decompilers -- CFR, Vineflower and Procyon -- and measures, per
decompiler, how much of the program each can turn back into **recompilable Java source**.

The honest metric is a DELTA, not an absolute. Decompilers differ in baseline quality (Procyon in
particular leaves a dirty baseline even on ordinary code), and a result is only evidence about the
*pinned* version of each tool reading *this* JAR -- a different or future version may do better or
worse. So the tool decompiles BOTH an `--original` (unobfuscated) and an `--obfuscated` JAR, counts
the fraction of each JAR's own top-level classes that recompile with `javac`, and reports the drop
(baseline - obfuscated). A larger drop is stronger evidence the transformation obstructs that
decompiler; the absolute obfuscated number alone is not, because the baseline is not 100%.

Scope and honesty (see also docs/strength-evaluation.md):
  * Structured decompilers only. A bytecode-direct reader (e.g. Krakatau) is NOT measured and is not
    claimed to be defeated -- say so in any writeup.
  * "Recompiles" here means `javac` emitted a class file for that source, with the JAR itself on the
    classpath so cross-references resolve. It is a proxy for "an analyst gets working Java back",
    not a proof of semantic equivalence.
  * Versions are pinned and checksum-verified. Each decompiler degrades independently: if its JAR
    cannot be obtained (offline / checksum mismatch), that decompiler's row is reported null rather
    than failing the run, exactly like analyze-recoverable-structure.py's CFR section.

Run from the repository root; needs the JDK (`javac`) and network access on first use (to cache the
decompiler JARs). `--self-test` runs offline and needs neither decompilers nor input JARs.
"""
import argparse
import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# Pinned, checksum-verified. Versions match the claim in Obfaryn-Pro's DecompilerResilienceTransformer
# ("CFR 0.152, Vineflower 1.12.0, Procyon 0.6.0") so harness results and that feature's doc line up.
TOOLS = {
    'cfr': {
        'version': '0.152',
        'url': 'https://repo1.maven.org/maven2/org/benf/cfr/0.152/cfr-0.152.jar',
        'sha256': 'f686e8f3ded377d7bc87d216a90e9e9512df4156e75b06c655a16648ae8765b2',
    },
    'vineflower': {
        'version': '1.12.0',
        'url': 'https://repo1.maven.org/maven2/org/vineflower/vineflower/1.12.0/vineflower-1.12.0.jar',
        'sha256': '1dfcfe974395734fa467ce620661c7623d05ba83670de0529b1fbd63ff548b9d',
    },
    'procyon': {
        'version': '0.6.0',
        # Procyon's standalone decompiler CLI is not on Maven Central; it is a GitHub release asset.
        'url': 'https://github.com/mstrobel/procyon/releases/download/v0.6.0/procyon-decompiler-0.6.0.jar',
        'sha256': '821da96012fc69244fa1ea298c90455ee4e021434bc796d3b9546ab24601b779',
    },
}

# Advisory: comment/markers a structured decompiler leaves when it gives up on a method or class.
GARBLE_MARKERS = (
    "Couldn't be decompiled",
    'could not be decompiled',
    'Unable to fully structure code',  # Procyon
    'Could not show all',
    '$FF:',  # Fernflower/Vineflower junk-comment prefix
    'unable to structure',
)


def tool_jar(name: str, cache: Path) -> Path | None:
    """The cached, checksum-verified decompiler JAR, or None if it cannot be obtained.

    Never raises: a missing/mismatched download degrades that decompiler's section of the report
    rather than aborting the whole run.
    """
    spec = TOOLS[name]
    cache.mkdir(parents=True, exist_ok=True)
    cached = cache / f'{name}-{spec["version"]}.jar'
    if cached.is_file() and hashlib.sha256(cached.read_bytes()).hexdigest() == spec['sha256']:
        return cached
    try:
        req = urllib.request.Request(spec['url'], headers={'User-Agent': 'obfaryn-resilience-harness'})
        with urllib.request.urlopen(req, timeout=60) as response:
            data = response.read()
    except Exception as error:  # noqa: BLE001 -- graceful degrade on any network/URL failure
        print(f'{name} {spec["version"]} download skipped ({error}); its section will be omitted.',
              file=sys.stderr)
        return None
    if hashlib.sha256(data).hexdigest() != spec['sha256']:
        print(f'{name} {spec["version"]} checksum mismatch; its section will be omitted.',
              file=sys.stderr)
        return None
    cached.write_bytes(data)
    return cached


def decompile(name: str, tool: Path, jar: Path, out_dir: Path) -> bool:
    """Decompile every class in `jar` into `out_dir` using decompiler `name` (its JAR is `tool`).

    Each tool has its own CLI shape. We do not trust exit codes alone (some tools return non-zero on
    partial failures yet still emit usable sources); the caller measures by what sources appeared.
    """
    out_dir.mkdir(parents=True, exist_ok=True)
    if name == 'cfr':
        cmd = ['java', '-jar', str(tool), str(jar), '--outputdir', str(out_dir), '--silent', 'true']
    elif name == 'vineflower':
        cmd = ['java', '-jar', str(tool), str(jar), str(out_dir)]
    elif name == 'procyon':
        cmd = ['java', '-jar', str(tool), '-jar', str(jar), '-o', str(out_dir)]
    else:
        raise ValueError(name)
    try:
        subprocess.run(cmd, capture_output=True, text=True, timeout=600)
    except Exception as error:  # noqa: BLE001
        print(f'{name} failed to run: {error}', file=sys.stderr)
        return False
    return any(out_dir.rglob('*.java'))


def top_level_classes(jar: Path, include: re.Pattern) -> set[str]:
    """Binary names of top-level (non-nested) classes in `jar` whose name matches `include`."""
    names = set()
    with zipfile.ZipFile(jar) as zf:
        for entry in zf.namelist():
            if not entry.endswith('.class') or entry.startswith('META-INF/'):
                continue
            binary = entry[:-len('.class')]
            simple = binary.rsplit('/', 1)[-1]
            if simple == 'module-info' or '$' in simple:
                continue
            if include.search(binary):
                names.add(binary)
    return names


def count_garble(sources: list[Path]) -> int:
    total = 0
    for src in sources:
        text = src.read_text(errors='replace')
        for marker in GARBLE_MARKERS:
            total += text.count(marker)
    return total


def recompile_count(sources_dir: Path, classpath: str, expected: set[str], release: int | None) -> int:
    """How many of `expected` top-level classes individually recompile with `javac`.

    Each source file is compiled on its own, with the analysed JAR on the classpath so references to
    sibling classes resolve against their compiled forms. Per-file (not all-at-once) on purpose: a
    single source the decompiler mangled into unparseable Java would otherwise abort the whole batch
    and emit nothing, undercounting every other class. The default sourcepath is the classpath, which
    holds no .java, so javac never implicitly pulls in a sibling source -- each file stands alone.
    """
    expected_sources = []
    for src in sorted(sources_dir.rglob('*.java')):
        binary = src.relative_to(sources_dir).with_suffix('').as_posix()
        simple = binary.rsplit('/', 1)[-1]
        if simple in ('module-info', 'package-info') or '$' in simple:
            continue
        if binary in expected:
            expected_sources.append(src)
    if not expected_sources:
        return 0
    recovered = 0
    with tempfile.TemporaryDirectory() as classes_dir:
        base = ['javac', '-proc:none', '-nowarn', '-encoding', 'UTF-8']
        if release is not None:
            base += ['--release', str(release)]
        if classpath:
            base += ['-cp', classpath]
        base += ['-d', classes_dir]
        for src in expected_sources:
            result = subprocess.run(base + [str(src)], capture_output=True, text=True)
            if result.returncode == 0:
                recovered += 1
    return recovered


def analyze_jar(jar: Path, include: re.Pattern, classpath: str, release: int | None,
                cache: Path, work: Path, which: list[str]) -> dict:
    expected = top_level_classes(jar, include)
    rows = {}
    for name in which:
        tool = tool_jar(name, cache)
        if tool is None:
            rows[name] = None
            continue
        out_dir = work / f'{jar.stem}-{name}'
        if out_dir.exists():
            shutil.rmtree(out_dir)
        ran = decompile(name, tool, jar, out_dir)
        if not ran:
            rows[name] = {'available': True, 'ran': False}
            continue
        sources = list(out_dir.rglob('*.java'))
        recompiled = recompile_count(out_dir, classpath, expected, release)
        rate = (recompiled / len(expected)) if expected else None
        rows[name] = {
            'available': True,
            'ran': True,
            'classes': len(expected),
            'sources_emitted': len(sources),
            'recompiled': recompiled,
            'recompile_rate': round(rate, 4) if rate is not None else None,
            'garble_markers': count_garble(sources),
        }
    return {'classes': len(expected), 'decompilers': rows}


def compute(original: Path, obfuscated: Path, include: re.Pattern, obf_include: re.Pattern,
            classpath: str, release: int | None, cache: Path, work: Path, which: list[str]) -> dict:
    base = analyze_jar(original, include, classpath_for(original, classpath), release, cache, work, which)
    prot = analyze_jar(obfuscated, obf_include, classpath_for(obfuscated, classpath), release, cache, work, which)
    deltas = {}
    for name in which:
        b, p = base['decompilers'].get(name), prot['decompilers'].get(name)
        if b and p and b.get('recompile_rate') is not None and p.get('recompile_rate') is not None:
            deltas[name] = round(b['recompile_rate'] - p['recompile_rate'], 4)
        else:
            deltas[name] = None
    return {
        'pinned': {n: TOOLS[n]['version'] for n in which},
        'original': {'jar': str(original), **base},
        'obfuscated': {'jar': str(obfuscated), **prot},
        'recompile_recovery_drop': deltas,
        'note': ('Recompile-recovery DROP = baseline recompile_rate minus obfuscated recompile_rate, '
                 'per structured decompiler, at the pinned versions. A larger drop is stronger '
                 'evidence of obstruction; the obfuscated rate alone is not, because baselines are '
                 'below 1.0. Structured decompilers only; a bytecode-direct reader is not measured.'),
    }


def classpath_for(jar: Path, extra: str) -> str:
    parts = [str(jar)]
    if extra:
        parts.append(extra)
    return ':'.join(parts)


def render_text(result: dict) -> str:
    lines = ['Decompiler-resilience (recompile-recovery delta)']
    lines.append('  pinned: ' + ', '.join(f'{k} {v}' for k, v in result['pinned'].items()))
    for side in ('original', 'obfuscated'):
        sec = result[side]
        lines.append(f'  {side}: {sec["jar"]}  ({sec["classes"]} top-level classes in scope)')
        for name, row in sec['decompilers'].items():
            if row is None:
                lines.append(f'    {name:11s}: skipped (unavailable -- offline or checksum mismatch)')
            elif not row.get('ran'):
                lines.append(f'    {name:11s}: did not run / emitted no sources')
            else:
                lines.append(
                    f'    {name:11s}: recompiled {row["recompiled"]}/{row["classes"]} '
                    f'(rate {row["recompile_rate"]}), sources {row["sources_emitted"]}, '
                    f'garble-markers {row["garble_markers"]}')
    lines.append('  recompile-recovery DROP (baseline - obfuscated; higher = more obstruction):')
    for name, drop in result['recompile_recovery_drop'].items():
        lines.append(f'    {name:11s}: {"n/a" if drop is None else drop}')
    lines.append('  ' + result['note'])
    return '\n'.join(lines)


def self_test() -> int:
    """Offline checks of the scoping, marker and recompile-counting logic. No network, no decompilers."""
    with tempfile.TemporaryDirectory() as d:
        d = Path(d)
        # top_level_classes: nested + module-info + META-INF excluded, include-regex honoured.
        jar = d / 'x.jar'
        with zipfile.ZipFile(jar, 'w') as zf:
            for e in ('app/Main.class', 'app/Main$1.class', 'app/Util.class',
                      'other/Thing.class', 'module-info.class', 'META-INF/x.class'):
                zf.writestr(e, b'\xca\xfe\xba\xbe')
        got = top_level_classes(jar, re.compile(r'^app/'))
        assert got == {'app/Main', 'app/Util'}, got

        # count_garble
        src = d / 'G.java'
        src.write_text('// $FF: Couldn\'t be decompiled\nclass G {}\n')
        assert count_garble([src]) == 2, count_garble([src])  # '$FF:' and "Couldn't be decompiled"

        # recompile_count: one good source compiles, one broken source does not; count is the good one.
        srcdir = d / 'srcs'
        (srcdir / 'app').mkdir(parents=True)
        (srcdir / 'app' / 'Good.java').write_text('package app; public class Good { public int v(){ return 1; } }\n')
        (srcdir / 'app' / 'Bad.java').write_text('package app; public class Bad { this is not java }\n')
        expected = {'app/Good', 'app/Bad'}
        n = recompile_count(srcdir, '', expected, None)
        assert n == 1, n
    print('self-test: OK (scoping, garble markers, recompile counting)')
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--original', type=Path, help='the unobfuscated JAR (recompile-recovery baseline)')
    parser.add_argument('--obfuscated', type=Path, help='the obfuscated JAR to measure')
    parser.add_argument('--include', default=r'.*',
                        help='regex over binary class names (e.g. ^app/) scoping the ORIGINAL jar; default all')
    parser.add_argument('--obf-include', default=None,
                        help='regex scoping the OBFUSCATED jar if its names differ (e.g. after '
                             '--flatten-packages); default: same as --include')
    parser.add_argument('--classpath', default='', help='extra dependency JARs/dirs for recompilation')
    parser.add_argument('--release', type=int, default=None, help='javac --release for recompilation (optional)')
    parser.add_argument('--decompilers', default='cfr,vineflower,procyon',
                        help='comma-separated subset of: cfr, vineflower, procyon')
    parser.add_argument('--cache-dir', type=Path, default=ROOT / 'build/decompiler-resilience/tools')
    parser.add_argument('--work-dir', type=Path, default=ROOT / 'build/decompiler-resilience/work')
    parser.add_argument('--json', type=Path, help='write the machine-readable result here')
    parser.add_argument('--self-test', action='store_true', help='run offline logic checks and exit')
    args = parser.parse_args()

    if args.self_test:
        return self_test()
    if not args.original or not args.obfuscated:
        parser.error('--original and --obfuscated are required (or use --self-test)')
    for p in (args.original, args.obfuscated):
        if not p.is_file():
            parser.error(f'no such JAR: {p}')

    which = [d.strip() for d in args.decompilers.split(',') if d.strip()]
    for name in which:
        if name not in TOOLS:
            parser.error(f'unknown decompiler {name!r}; choose from {", ".join(TOOLS)}')
    include = re.compile(args.include)
    obf_include = re.compile(args.obf_include) if args.obf_include else include

    args.work_dir.mkdir(parents=True, exist_ok=True)
    result = compute(args.original, args.obfuscated, include, obf_include, args.classpath,
                     args.release, args.cache_dir, args.work_dir, which)
    print(render_text(result))
    if args.json:
        args.json.write_text(json.dumps(result, indent=2), encoding='utf-8')
        print(f'\nwrote {args.json}')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
