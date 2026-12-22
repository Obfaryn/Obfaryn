#!/usr/bin/env python3
"""Build, transform, and execute a real Ktor (Netty) HTTP server application.

This networked compatibility check builds a pinned Ktor server fixture that exercises a realistic
Kotlin stack: coroutine request handlers, Netty engine, routing with path/body parameters, and
``ContentNegotiation`` backed by ``kotlinx.serialization`` (compiler-generated ``@Serializable``
serializers resolved reflectively at each ``call.respond`` site). It records the original server's
HTTP responses, then starts each transformed plain application JAR against the same external
dependency classpath (the original application JAR is never on the transformed run's classpath) and
requires byte-identical response bodies and status codes.

Library dependencies are resolved into an isolated Gradle user home (default
``<repo>/build/compat-gradle-home``, which is gitignored) so this check never writes into the
developer's ``~/.gradle`` cache. Override with ``--gradle-user-home`` or ``$OBFARYN_COMPAT_GRADLE_HOME``.

Conditions exercised (each must reproduce the original responses):
  * ``oss-strong``        - OSS recipe, strong profile, light control flow, integer arithmetic, call indirection.
  * ``pro-plain``         - the above plus the Pro provider with ``pro:encrypt-classes=false`` (in-place hardening).
  * ``pro-encrypt``       - the above plus ``pro:encrypt-classes=true`` (encrypted classes + custom loader).

The Pro conditions are skipped (not failed) when no Pro extension JAR is found; pass ``--pro-extension``
or build ``Obfaryn-Pro`` first. ``--condition`` selects a subset. This check covers only the pinned
Ktor/Kotlin/JVM actually run here, not other versions, engines, or production traffic patterns.
"""
import argparse
import json
import os
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KTOR_VERSION = '3.6.3'
KOTLIN_VERSION = '2.2.0'
JAVA = str(Path(os.environ['JAVA_HOME']) / 'bin/java') if os.environ.get('JAVA_HOME') else 'java'
CLI = ROOT / 'obfaryn-cli/build/install/obfaryn/bin/obfaryn'
DEFAULT_PRO_GLOB = '/srv/dev/Obfaryn-Pro/build/libs/Obfaryn-Pro-*.jar'


def run(args, cwd=ROOT, timeout=600, env=None):
    result = subprocess.run(list(map(str, args)), cwd=cwd, capture_output=True, text=True,
                            timeout=timeout, env=env)
    if result.returncode:
        raise RuntimeError(f'Command failed ({result.returncode}): {args}\n{result.stdout}\n{result.stderr}')
    return result.stdout.strip()


def write(path, content):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding='utf-8')


def free_port():
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]


def manifest_main_class(jar):
    """Read the launch entry point from a JAR's manifest.

    The obfuscator rewrites Main-Class for some modes (e.g. the Pro encrypted-class loader
    bootstrap), so the correct entry class is whatever the transformed JAR declares, not a
    hard-coded name.
    """
    import zipfile
    with zipfile.ZipFile(jar) as archive:
        manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8')
    for line in manifest.splitlines():
        key, separator, value = line.partition(':')
        if separator and key.strip() == 'Main-Class':
            return value.strip()
    raise RuntimeError(f'no Main-Class in manifest of {jar}')


def write_fixture(work):
    write(work / 'settings.gradle.kts', 'rootProject.name = "obfaryn-ktor-runtime-fixture"\n')
    write(work / 'build.gradle.kts', f'''plugins {{
  kotlin("jvm") version "{KOTLIN_VERSION}"
  kotlin("plugin.serialization") version "{KOTLIN_VERSION}"
}}
repositories {{ mavenCentral() }}
dependencies {{
  implementation(platform("io.ktor:ktor-bom:{KTOR_VERSION}"))
  implementation("io.ktor:ktor-server-netty")
  implementation("io.ktor:ktor-server-content-negotiation")
  implementation("io.ktor:ktor-serialization-kotlinx-json")
  implementation("io.ktor:ktor-server-status-pages")
  runtimeOnly("ch.qos.logback:logback-classic:1.5.12")
}}
kotlin {{ jvmToolchain(21) }}
tasks.jar {{
  manifest {{ attributes["Main-Class"] = "fixture.MainKt" }}
}}
tasks.register<Copy>("copyRuntimeClasspath") {{
  from(configurations.runtimeClasspath)
  into(layout.buildDirectory.dir("runtime"))
}}
''')
    write(work / 'src/main/kotlin/fixture/model/Model.kt', '''package fixture.model

import kotlinx.serialization.Serializable

@Serializable
data class Echo(val message: String, val length: Int, val upper: String)

@Serializable
data class SumRequest(val values: List<Int>, val label: String)

@Serializable
data class SumResult(val label: String, val total: Int, val count: Int)
''')
    write(work / 'src/main/kotlin/fixture/Main.kt', '''package fixture

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import fixture.model.Echo
import fixture.model.SumRequest
import fixture.model.SumResult
import kotlinx.coroutines.delay
import java.util.concurrent.CountDownLatch

object Calculator {
  fun summarize(request: SumRequest): SumResult =
    SumResult(request.label, request.values.sum(), request.values.size)
}

fun Application.module() {
  install(ContentNegotiation) { json() }
  install(StatusPages) {
    exception<Throwable> { call, cause ->
      call.respondText("error:${cause.message}", status = HttpStatusCode.InternalServerError)
    }
  }
  routing {
    get("/health") { call.respondText("OBFKTOR-OK") }
    get("/echo/{msg}") {
      val msg = call.parameters["msg"] ?: ""
      delay(1)
      call.respond(Echo(msg, msg.length, msg.uppercase()))
    }
    post("/sum") {
      val request = call.receive<SumRequest>()
      call.respond(Calculator.summarize(request))
    }
  }
}

fun main(args: Array<String>) {
  val port = args.getOrNull(0)?.toInt() ?: 8080
  val server = embeddedServer(Netty, port = port, host = "127.0.0.1") { module() }
  server.start(wait = false)
  println("OBFKTOR-LISTENING $port")
  System.out.flush()
  CountDownLatch(1).await()
}
''')


def http_get(url, timeout=10):
    with urllib.request.urlopen(url, timeout=timeout) as response:
        return response.status, response.read().decode('utf-8')


def http_post_json(url, payload, timeout=10):
    data = json.dumps(payload).encode('utf-8')
    request = urllib.request.Request(url, data=data, headers={'Content-Type': 'application/json'},
                                     method='POST')
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, response.read().decode('utf-8')


def probe(port):
    """Exercise the running server and return a normalized response fingerprint."""
    base = f'http://127.0.0.1:{port}'
    results = {}
    results['health'] = http_get(f'{base}/health')
    results['echo'] = http_get(f'{base}/echo/hello')
    results['sum'] = http_post_json(f'{base}/sum', {'values': [3, 4, 5], 'label': 'demo'})
    return results


def launch_and_probe(classpath, main_class, label, timeout=60):
    port = free_port()
    process = subprocess.Popen([JAVA, '-Xverify:all', '-cp', classpath, main_class, str(port)],
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    try:
        deadline = time.time() + timeout
        ready = False
        captured = []
        while time.time() < deadline:
            if process.poll() is not None:
                captured.append(process.stdout.read())
                raise RuntimeError(f'[{label}] process exited early:\n' + ''.join(captured))
            line = process.stdout.readline()
            if line:
                captured.append(line)
                if 'OBFKTOR-LISTENING' in line:
                    ready = True
                    break
        if not ready:
            raise RuntimeError(f'[{label}] server did not report readiness:\n' + ''.join(captured))
        # Give Netty a moment to bind the channel after the log line.
        time.sleep(1.0)
        return probe(port)
    finally:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()


def obfuscate(original, output, dependencies, extra, report):
    command = [CLI, 'obfuscate', original, '--output', output,
               '--application-package', 'fixture', '--keep', 'fixture.MainKt',
               '--keep', 'fixture.model.**',
               '--protection', 'strong', '--control-flow-mode', 'light',
               '--integer-arithmetic', '--call-indirection', '--verify-output',
               '--report', report, '--seed', '20261222']
    for dependency in dependencies:
        command.extend(['--classpath', dependency])
    command.extend(extra)
    run(command, timeout=600)


def main():
    parser = argparse.ArgumentParser(description='Ktor runtime compatibility check')
    parser.add_argument('--gradle-user-home',
                        default=os.environ.get('OBFARYN_COMPAT_GRADLE_HOME',
                                               str(ROOT / 'build/compat-gradle-home')))
    parser.add_argument('--pro-extension', default=None,
                        help='Pro provider JAR (default: newest matching %s)' % DEFAULT_PRO_GLOB)
    parser.add_argument('--condition', action='append',
                        choices=['oss-strong', 'pro-plain', 'pro-encrypt'],
                        help='Restrict to these conditions; repeatable.')
    parser.add_argument('--work-dir', default=None,
                        help='Reuse this build directory instead of a throwaway temp dir.')
    arguments = parser.parse_args()

    if not CLI.is_file():
        raise SystemExit('Run :obfaryn-cli:installDist first')

    pro_extension = None
    if arguments.pro_extension:
        pro_extension = Path(arguments.pro_extension)
    else:
        matches = sorted(Path('/').glob(DEFAULT_PRO_GLOB.lstrip('/')))
        if matches:
            pro_extension = matches[-1]

    conditions = arguments.condition or ['oss-strong', 'pro-plain', 'pro-encrypt']
    gradle_home = Path(arguments.gradle_user_home).resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)
    env = dict(os.environ, GRADLE_USER_HOME=str(gradle_home))

    import tempfile
    context = (tempfile.TemporaryDirectory(prefix='obfaryn-ktor-runtime-')
               if not arguments.work_dir else None)
    work = Path(arguments.work_dir) if arguments.work_dir else Path(context.name)
    work.mkdir(parents=True, exist_ok=True)
    try:
        write_fixture(work)
        print(f'Building Ktor {KTOR_VERSION} fixture (Gradle user home: {gradle_home}) ...')
        run([ROOT / 'gradlew', '-p', work, '--no-daemon', '-g', str(gradle_home),
             'jar', 'copyRuntimeClasspath'], timeout=1200, env=env)
        original = work / 'build/libs/obfaryn-ktor-runtime-fixture.jar'
        dependencies = sorted((work / 'build/runtime').glob('*.jar'))
        if not original.is_file() or not dependencies:
            raise RuntimeError('fixture build did not produce the expected artifacts')
        dep_cp = os.pathsep.join(map(str, dependencies))

        print('Probing original server ...')
        baseline = launch_and_probe(f'{original}{os.pathsep}{dep_cp}',
                                    manifest_main_class(original), 'original')
        if baseline['health'] != (200, 'OBFKTOR-OK'):
            raise AssertionError(f'unexpected original baseline: {baseline}')
        print(f'  baseline: {baseline}')

        passed = []
        for condition in conditions:
            if condition.startswith('pro') and not pro_extension:
                print(f'SKIP {condition}: no Pro extension JAR found')
                continue
            extra = []
            if condition == 'pro-plain':
                extra = ['--extension', str(pro_extension), '--package', 'pro',
                         '--platform-option', 'pro:encrypt-classes=false']
            elif condition == 'pro-encrypt':
                extra = ['--extension', str(pro_extension), '--package', 'pro',
                         '--platform-option', 'pro:encrypt-classes=true']
            output = work / f'build/transformed-{condition}.jar'
            report = work / f'build/report-{condition}.json'
            print(f'Transforming + probing [{condition}] ...')
            obfuscate(original, output, dependencies, extra, report)
            result = launch_and_probe(f'{output}{os.pathsep}{dep_cp}',
                                      manifest_main_class(output), condition)
            if result != baseline:
                raise AssertionError(f'[{condition}] response mismatch\n'
                                     f'  expected {baseline}\n  actual   {result}')
            passed.append(condition)
            print(f'  [{condition}] OK (responses identical to original)')

        print()
        print(f'Ktor {KTOR_VERSION}: routing, path/body params, coroutine handlers, '
              f'kotlinx.serialization content negotiation and transformed execution passed '
              f'for conditions: {", ".join(passed) if passed else "(none run)"}')
    finally:
        if context is not None:
            context.cleanup()


if __name__ == '__main__':
    main()
