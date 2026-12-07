#!/usr/bin/env python3
"""Run an obfuscated plugin on a REAL Paper server and compare it with the unobfuscated plugin.

This is the live-server check the other Paper tests (MockBukkit, classpath JAR checks) cannot give:
a downloaded Paper server loads the plugin through its real plugin loader, delivers a real event
(`ServerLoadEvent`, so no player is needed), runs a real scheduler task, executes a console command
through the plugin's command executor and reads a bundled config resource. The probe plugin lives
in `platform-tests/paper-live/plugin`; every behavior it exercises prints an `OBFPROBE ...` marker.
The obfuscated run must print exactly the same markers as the control run, and the obfuscated JAR
must really be transformed (renamed classes, no plaintext literal).

It is NETWORKED (it downloads the Paper server from fill.papermc.io, verified against the SHA-256
the API reports), starts a server on a temporary directory and a free port, and needs JDK 21+ for
Paper 1.21.x. Starting Paper requires accepting the Mojang EULA (https://aka.ms/MinecraftEULA);
this script writes `eula=true` only when you pass `--accept-eula`, which is your acceptance.

Prepare with :obfaryn-cli:installDist :platforms:paper:jar. This establishes behavior for the tested
Paper version, JVM and this probe only; it is not a compatibility guarantee for other plugins.

Usage:
  scripts/verify-paper-live.py --accept-eula [--paper-version 1.21.1] [--java PATH]
      [--cache-dir DIR] [--timeout SECONDS] [--keep-logs DIR]
"""
import argparse
import hashlib
import json
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CLI = ROOT / 'obfaryn-cli/build/install/obfaryn/bin/obfaryn'
PROBE = ROOT / 'platform-tests/paper-live/plugin'
API = 'https://fill.papermc.io/v3/projects/paper/versions/{version}/builds/latest'
APP_PACKAGE = 'com.peco2282.obfaryn.live'
SECRET = 'plain-text-literal-12345'
EXPECTED = [
    'enabled secret=plain-text-literal-12345 arithmetic=1379',
    'config message=from-config',
    'scheduler task ran',
    'listener received ServerLoadEvent type=STARTUP',
    'command executor ran label=obfprobe',
]


def run(args, **kwargs):
    result = subprocess.run(list(map(str, args)), capture_output=True, text=True, **kwargs)
    if result.returncode:
        raise RuntimeError(f'Command failed: {args}\n{result.stdout}{result.stderr}')
    return result.stdout


def request(url):
    # The download host rejects Python's default User-Agent; a generic client name is enough.
    return urllib.request.Request(url, headers={'User-Agent': 'obfaryn-verify-paper-live'})


def fetch_paper(version, cache_dir):
    with urllib.request.urlopen(request(API.format(version=version)), timeout=60) as response:
        build = json.load(response)
    download = build['downloads']['server:default']
    target = cache_dir / download['name']
    expected = download['checksums']['sha256']

    def sha256(path):
        digest = hashlib.sha256()
        with path.open('rb') as f:
            for chunk in iter(lambda: f.read(1 << 20), b''):
                digest.update(chunk)
        return digest.hexdigest()

    if not target.is_file() or sha256(target) != expected:
        cache_dir.mkdir(parents=True, exist_ok=True)
        part = target.with_suffix('.part')
        with urllib.request.urlopen(request(download['url']), timeout=300) as response, part.open('wb') as out:
            shutil.copyfileobj(response, out)
        part.replace(target)
        if sha256(target) != expected:
            raise RuntimeError(f'SHA-256 mismatch for {target.name}')
    return target


def free_port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


def prepare_server(directory, paper_jar, java, accept_eula):
    directory.mkdir(parents=True)
    shutil.copy(paper_jar, directory / 'paper.jar')
    (directory / 'eula.txt').write_text(f'eula={"true" if accept_eula else "false"}\n')
    (directory / 'server.properties').write_text('\n'.join([
        'online-mode=false', f'server-port={free_port()}', 'server-ip=127.0.0.1', 'level-type=minecraft:flat',
        'generate-structures=false', 'spawn-protection=0', 'max-tick-time=-1', 'view-distance=2',
        'simulation-distance=2', 'enable-command-block=false', 'spawn-monsters=false', 'motd=obfaryn-live', '']))


def compile_probe(server, java, work):
    """Compile the probe against the API classes Paper itself patched into versions/ and libraries/."""
    run([java, '-Dpaperclip.patchonly=true', '-jar', 'paper.jar'], cwd=server)
    classpath = [str(p) for p in (server / 'versions').rglob('*.jar')] + \
                [str(p) for p in (server / 'libraries').rglob('*.jar')]
    classes = work / 'classes'
    classes.mkdir()
    sources = [str(p) for p in PROBE.rglob('*.java')]
    javac = Path(java).parent / 'javac'
    run([javac if javac.exists() else 'javac', '--release', '21', '-cp', ':'.join(classpath),
         '-d', classes, *sources])
    for descriptor in ('plugin.yml', 'config.yml'):
        shutil.copy(PROBE / descriptor, classes / descriptor)
    jar = work / 'probe.jar'
    with zipfile.ZipFile(jar, 'w', zipfile.ZIP_DEFLATED) as z:
        for path in sorted(classes.rglob('*')):
            if path.is_file():
                z.write(path, path.relative_to(classes).as_posix())
    return jar, classpath


def obfuscate(jar, classpath, extension, work):
    out = work / 'probe-obfuscated.jar'
    args = [CLI, jar, '-o', out, '--platform', 'paper', '--extension', extension,
            '--application-package', APP_PACKAGE, '--protection', 'strong', '--verify-output']
    for entry in classpath:
        args += ['--classpath', entry]
    run(args)
    return out


def run_server(server, java, plugin_jar, timeout):
    """Start Paper with exactly one plugin, drive it through the console and return its log lines."""
    plugins = server / 'plugins'
    shutil.rmtree(plugins, ignore_errors=True)
    plugins.mkdir()
    shutil.copy(plugin_jar, plugins / 'probe.jar')
    process = subprocess.Popen([str(java), '-Xmx1G', '-jar', 'paper.jar', '--nogui'], cwd=server,
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                               text=True, bufsize=1)
    lines = []

    def pump():
        for line in process.stdout:
            lines.append(line.rstrip('\n'))
    reader = threading.Thread(target=pump, daemon=True)
    reader.start()

    def wait_for(pattern, seconds):
        deadline = time.time() + seconds
        while time.time() < deadline:
            if any(re.search(pattern, line) for line in list(lines)):
                return True
            if process.poll() is not None:
                return False
            time.sleep(0.2)
        return False

    try:
        started = wait_for(r'Done \(', timeout)
        if started:
            process.stdin.write('obfprobe\n')
            process.stdin.flush()
            wait_for(r'OBFPROBE command executor ran', 30)
        if process.poll() is None:
            process.stdin.write('stop\n')
            process.stdin.flush()
        try:
            process.wait(timeout=60)
        except subprocess.TimeoutExpired:
            process.kill()
            raise RuntimeError('Paper did not stop within 60 s')
        if not started:
            raise RuntimeError('Paper did not finish starting:\n' + '\n'.join(lines[-40:]))
    finally:
        if process.poll() is None:
            process.kill()
        reader.join(timeout=5)
    return lines


def markers(lines):
    found = []
    for line in lines:
        match = re.search(r'OBFPROBE (.*)$', line)
        if match:
            found.append(match.group(1).strip())
    return found


def problems(lines):
    return [line for line in lines if re.search(r'\[(ERROR|SEVERE)\]|Could not load|Error occurred while enabling', line)]


def check_obfuscated(jar):
    with zipfile.ZipFile(jar) as z:
        names = z.namelist()
        text = ''.join(z.read(n).decode('latin-1') for n in names if n.endswith('.class'))
    base = APP_PACKAGE.replace('.', '/')
    for original in ('LiveListener', 'LiveCommand', 'Secrets'):
        if f'{base}/{original}.class' in names:
            raise RuntimeError(f'{original} was not renamed in the obfuscated JAR')
    if SECRET in text:
        raise RuntimeError('the string literal is still plaintext in the obfuscated JAR')
    if f'{base}/LivePlugin.class' not in names:
        raise RuntimeError('the plugin main class must keep its name (plugin.yml main)')


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--accept-eula', action='store_true',
                        help='accept the Mojang EULA (https://aka.ms/MinecraftEULA) for the throwaway server')
    parser.add_argument('--paper-version', default='1.21.1')
    parser.add_argument('--java', default='java')
    parser.add_argument('--cache-dir', type=Path, default=ROOT / 'build/paper-live')
    parser.add_argument('--timeout', type=int, default=240, help='seconds to wait for the server to start')
    parser.add_argument('--keep-logs', type=Path, help='copy both server logs into this directory')
    args = parser.parse_args()
    if not args.accept_eula:
        raise SystemExit('Starting Paper requires accepting the Mojang EULA; re-run with --accept-eula.')
    version = next(line.split('=', 1)[1].strip()
                   for line in (ROOT / 'gradle.properties').read_text().splitlines()
                   if line.startswith('releaseVersion='))
    extension = ROOT / f'platforms/paper/build/libs/obfaryn-platform-paper-{version}.jar'
    if not CLI.is_file() or not extension.is_file():
        raise SystemExit('Run :obfaryn-cli:installDist :platforms:paper:jar first')

    paper = fetch_paper(args.paper_version, args.cache_dir)
    with tempfile.TemporaryDirectory(prefix='obfaryn-paper-live-') as temp:
        work = Path(temp)
        server = work / 'server'
        prepare_server(server, paper, args.java, args.accept_eula)
        probe, classpath = compile_probe(server, args.java, work)
        obfuscated = obfuscate(probe, classpath, extension, work)
        check_obfuscated(obfuscated)
        logs = {}
        for label, jar in (('control', probe), ('obfuscated', obfuscated)):
            logs[label] = run_server(server, args.java, jar, args.timeout)
            print(f'{label}: {len(markers(logs[label]))} markers, {len(problems(logs[label]))} problem lines')
        if args.keep_logs:
            args.keep_logs.mkdir(parents=True, exist_ok=True)
            for label, lines in logs.items():
                (args.keep_logs / f'paper-{label}.log').write_text('\n'.join(lines) + '\n')
        failures = []
        for label, lines in logs.items():
            found = markers(lines)
            for expected in EXPECTED:
                if expected not in found:
                    failures.append(f'{label}: missing marker "{expected}" (got {found})')
            for line in problems(lines):
                failures.append(f'{label}: problem line: {line}')
        if sorted(markers(logs['control'])) != sorted(markers(logs['obfuscated'])):
            failures.append('obfuscated markers differ from the control run')
        if failures:
            raise SystemExit('\n'.join(failures))
    print(f'Paper {args.paper_version} live check OK: the obfuscated plugin behaves like the original')


if __name__ == '__main__':
    sys.exit(main())
