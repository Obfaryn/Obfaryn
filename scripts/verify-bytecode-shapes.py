#!/usr/bin/env python3
"""Obfuscate and run a self-contained class that exercises many tricky bytecode shapes.

This is a dependency-free correctness stressor (javac only, no Gradle, no network) aimed at the
control-flow and exception-handling passes, which rewrite block layout and exception tables. The
fixture packs shapes that compile to awkward bytecode: a default-only switch, a dense tableswitch, a
string switch (hash + equals two-level dispatch), synchronized blocks, try/catch/finally and
try-with-resources (compiler-synthesized exception tables), labeled break/continue over nested loops,
a do/while, and ternary chains. It prints a deterministic aggregate.

Each transformed JAR must reproduce the original output, under several obfuscation configurations
including the most aggressive control-flow path (``dispatch``/flattening). Pro conditions are included
when a Pro extension JAR is present. No external dependencies, so the JAR is self-contained and this
never touches ``~/.gradle``.
"""
import argparse
import os
import subprocess
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA_HOME = os.environ.get('JAVA_HOME')
JAVA = str(Path(JAVA_HOME) / 'bin/java') if JAVA_HOME else 'java'
JAVAC = str(Path(JAVA_HOME) / 'bin/javac') if JAVA_HOME else 'javac'
JAR = str(Path(JAVA_HOME) / 'bin/jar') if JAVA_HOME else 'jar'
CLI = ROOT / 'obfaryn-cli/build/install/obfaryn/bin/obfaryn'
DEFAULT_PRO_GLOB = '/srv/dev/Obfaryn-Pro/build/libs/Obfaryn-Pro-*.jar'

SOURCE = r'''package fixture;
import java.util.*;
public class Shapes {
  static int defaultOnly(int x) { switch (x) { default: return 9; } }

  static String dense(int x) {
    switch (x) {
      case 0: return "a"; case 1: return "b"; case 2: return "c";
      case 3: return "d"; case 4: return "e"; default: return "z";
    }
  }

  static int stringSwitch(String s) {
    switch (s) {
      case "alpha": return 1;
      case "beta": return 2;
      case "gamma": return 3;
      default: return 0;
    }
  }

  static int synced(int n) {
    Object lock = new Object();
    int total = 0;
    synchronized (lock) { for (int i = 0; i < n; i++) total += i; }
    return total;
  }

  static int tryFinally(int n) {
    int acc = 0;
    try {
      for (int i = 0; i < n; i++) { if (i == 3) throw new RuntimeException("x"); acc += i; }
    } catch (RuntimeException e) { acc += 100;
    } finally { acc += 1000; }
    return acc;
  }

  static int tryWithResources(int n) {
    class R implements AutoCloseable { int v; R(int v){this.v=v;} public void close(){} }
    int acc = 0;
    try (R r = new R(n)) { acc += r.v * 2; }
    return acc;
  }

  static int labeled(int n) {
    int count = 0;
    outer:
    for (int i = 0; i < n; i++) {
      for (int j = 0; j < n; j++) {
        if (j > i) continue outer;
        if (i * j > 6) break outer;
        count++;
      }
    }
    return count;
  }

  static long doWhile(int n) {
    long acc = 0; int i = 0;
    do { acc += i; i++; } while (i < n);
    return acc;
  }

  static int ternary(int x) { return x < 0 ? -1 : x == 0 ? 0 : x < 10 ? 1 : 2; }

  public static void main(String[] a) {
    long h = 0;
    for (int x = -2; x <= 6; x++) h = h * 31 + defaultOnly(x);
    for (int x = -1; x <= 6; x++) h = h * 31 + dense(x).hashCode();
    for (String s : new String[]{"alpha","beta","gamma","delta"}) h = h * 31 + stringSwitch(s);
    for (int n = 0; n <= 5; n++) h = h * 31 + synced(n);
    for (int n = 0; n <= 6; n++) h = h * 31 + tryFinally(n);
    for (int n = 0; n <= 5; n++) h = h * 31 + tryWithResources(n);
    for (int n = 0; n <= 6; n++) h = h * 31 + labeled(n);
    for (int n = 1; n <= 6; n++) h = h * 31 + doWhile(n);
    for (int x = -3; x <= 12; x++) h = h * 31 + ternary(x);
    System.out.println("OBFSHAPES " + h);
  }
}
'''


def run(args, timeout=300):
    result = subprocess.run(list(map(str, args)), capture_output=True, text=True, timeout=timeout)
    return result


def manifest_main_class(jar):
    with zipfile.ZipFile(jar) as archive:
        manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8')
    for line in manifest.splitlines():
        key, separator, value = line.partition(':')
        if separator and key.strip() == 'Main-Class':
            return value.strip()
    raise RuntimeError(f'no Main-Class in manifest of {jar}')


def main():
    parser = argparse.ArgumentParser(description='Bytecode-shape control-flow stressor')
    parser.add_argument('--pro-extension', default=None)
    arguments = parser.parse_args()
    if not CLI.is_file():
        raise SystemExit('Run :obfaryn-cli:installDist first')

    pro_extension = Path(arguments.pro_extension) if arguments.pro_extension else None
    if pro_extension is None:
        matches = sorted(Path('/').glob(DEFAULT_PRO_GLOB.lstrip('/')))
        if matches:
            pro_extension = matches[-1]

    with tempfile.TemporaryDirectory(prefix='obfaryn-shapes-') as tmp:
        work = Path(tmp)
        src = work / 'fixture/Shapes.java'
        src.parent.mkdir(parents=True, exist_ok=True)
        src.write_text(SOURCE, encoding='utf-8')
        out = work / 'classes'
        out.mkdir()
        res = run([JAVAC, '-d', out, src])
        if res.returncode:
            raise RuntimeError(f'javac failed:\n{res.stderr}')
        jar = work / 'shapes.jar'
        res = run([JAR, 'cfe', jar, 'fixture.Shapes', '-C', out, '.'])
        if res.returncode:
            raise RuntimeError(f'jar failed:\n{res.stderr}')

        baseline = run([JAVA, '-cp', jar, 'fixture.Shapes'])
        if baseline.returncode or 'OBFSHAPES' not in baseline.stdout:
            raise RuntimeError(f'baseline failed: {baseline.stdout}{baseline.stderr}')
        expected = baseline.stdout.strip()
        print(f'  baseline: {expected}')

        # (label, extra obfuscate args)
        configs = [
            ('oss-light', ['--control-flow-mode', 'light', '--integer-arithmetic', '--call-indirection']),
            ('oss-dispatch', ['--control-flow-mode', 'dispatch', '--integer-arithmetic', '--call-indirection']),
            ('oss-strong', ['--protection', 'strong', '--control-flow-mode', 'light',
                            '--integer-arithmetic', '--call-indirection']),
        ]
        if pro_extension:
            configs.append(('pro-plain', ['--protection', 'strong', '--control-flow-mode', 'light',
                                          '--integer-arithmetic', '--call-indirection',
                                          '--extension', str(pro_extension), '--package', 'pro',
                                          '--platform-option', 'pro:encrypt-classes=false']))
            configs.append(('pro-encrypt', ['--protection', 'strong', '--control-flow-mode', 'dispatch',
                                            '--integer-arithmetic', '--call-indirection',
                                            '--extension', str(pro_extension), '--package', 'pro',
                                            '--platform-option', 'pro:encrypt-classes=true']))

        passed = []
        for label, extra in configs:
            output = work / f'shapes-{label}.jar'
            command = [CLI, 'obfuscate', jar, '--output', output,
                       '--application-package', 'fixture', '--keep', 'fixture.Shapes',
                       '--verify-output', '--seed', '20261222'] + extra
            res = run(command, timeout=300)
            if res.returncode:
                raise RuntimeError(f'[{label}] obfuscate failed:\n{res.stdout}\n{res.stderr}')
            run_res = run([JAVA, '-cp', output, manifest_main_class(output)])
            actual = run_res.stdout.strip()
            if run_res.returncode or actual != expected:
                raise AssertionError(f'[{label}] mismatch (exit {run_res.returncode})\n'
                                     f'  expected {expected}\n  actual   {actual}\n{run_res.stderr[:800]}')
            passed.append(label)
            print(f'  [{label}] OK')

        print()
        print('Bytecode shapes (default-only/dense/string switch, synchronized, try-finally, '
              'try-with-resources, labeled break/continue, do-while, ternary) survived: '
              + ', '.join(passed))


if __name__ == '__main__':
    main()
