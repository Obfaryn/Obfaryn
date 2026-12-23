#!/usr/bin/env python3
"""Build, transform, and execute a real Spring Boot Web (MVC) REST application over HTTP.

This complements ``verify-springboot-runtime.py`` (which runs a ``WebApplicationType.NONE`` context
exercising DI, configuration binding, scheduling, events and async) by covering the full embedded
web stack: an embedded Tomcat connector, ``@RestController`` request mapping, path and body
parameters, and Jackson HTTP message conversion (reflective property binding). It records the
original server's HTTP responses, then starts each transformed plain application JAR against the
same external dependency classpath (the original application JAR is never on the transformed run's
classpath) and requires byte-identical response bodies and status codes.

Library dependencies resolve into an isolated Gradle user home (default ``<repo>/build/compat-gradle-home``,
gitignored) so this check never writes into ``~/.gradle``. Override with ``--gradle-user-home`` or
``$OBFARYN_COMPAT_GRADLE_HOME``.

Conditions (each must reproduce the original responses):
  * ``oss-strong`` - OSS recipe, strong profile, light control flow, integer arithmetic, call indirection.
  * ``pro-plain``  - the above plus the Pro provider with ``pro:encrypt-classes=false`` (in-place hardening).

``pro-encrypt`` (``pro:encrypt-classes=true``) is deliberately NOT in the default set: encrypting the
application classes and loading them through the Pro custom loader is incompatible with Spring's
classpath component scanning, which enumerates ``.class`` resources to discover ``@Component``/
``@RestController`` beans — the encrypted classes are invisible to that scan, so no controllers are
mapped (requests 404). This is the same reason the Pro provider documents ``encrypt-classes=false``
for hosts that load classes by name (Spring, Paper). You can still pass ``--condition pro-encrypt`` to
observe it, but it is expected to fail for a component-scanned framework.

Two keeps the fixture relies on, both standard remedies rather than engine bugs:
  * ``--keep 'fixture.model.**'`` - Jackson binds JSON to the DTOs by reflecting on their property
    names, which renaming would change.
  * ``--keep-method-parameters`` - Spring MVC infers ``@PathVariable``/``@RequestParam`` names from the
    ``MethodParameters`` attribute, which the default recipe strips; keep it or name the bindings
    explicitly (e.g. ``@PathVariable("msg")``).

Pro conditions are skipped (not failed) when no Pro extension JAR is found. ``--condition`` selects a
subset. This covers only the pinned Spring Boot / JVM actually run here, not other versions or
production traffic patterns.
"""
import argparse
import json
import os
import socket
import subprocess
import time
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BOOT_VERSION = '4.1.2'
JAVA = str(Path(os.environ['JAVA_HOME']) / 'bin/java') if os.environ.get('JAVA_HOME') else 'java'
CLI = ROOT / 'obfaryn-cli/build/install/obfaryn/bin/obfaryn'
DEFAULT_PRO_GLOB = '/srv/dev/Obfaryn-Pro/build/libs/Obfaryn-Pro-*.jar'


def run(args, cwd=ROOT, timeout=1200, env=None):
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
    with zipfile.ZipFile(jar) as archive:
        manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8')
    for line in manifest.splitlines():
        key, separator, value = line.partition(':')
        if separator and key.strip() == 'Main-Class':
            return value.strip()
    raise RuntimeError(f'no Main-Class in manifest of {jar}')


def write_fixture(work):
    write(work / 'settings.gradle.kts', 'rootProject.name = "obfaryn-spring-web-fixture"\n')
    write(work / 'build.gradle.kts', f'''plugins {{ java }}
repositories {{ mavenCentral() }}
dependencies {{
  implementation(platform("org.springframework.boot:spring-boot-dependencies:{BOOT_VERSION}"))
  implementation("org.springframework.boot:spring-boot-starter-web")
}}
java {{ sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }}
tasks.withType<JavaCompile>().configureEach {{
  options.release.set(17)
  options.compilerArgs.add("-parameters")  // Spring MVC @PathVariable/@RequestParam name inference
}}
tasks.jar {{
  manifest {{
    attributes["Main-Class"] = "fixture.Application"
    attributes["Start-Class"] = "fixture.Application"
  }}
}}
tasks.register<Copy>("copyRuntimeClasspath") {{
  from(configurations.runtimeClasspath)
  into(layout.buildDirectory.dir("runtime"))
}}
''')
    # DTOs live in a kept package so Jackson's reflective property binding survives renaming.
    write(work / 'src/main/java/fixture/model/Echo.java', '''package fixture.model;
public record Echo(String message, int length, String upper) {}
''')
    write(work / 'src/main/java/fixture/model/SumRequest.java', '''package fixture.model;
import java.util.List;
public class SumRequest {
  private List<Integer> values;
  private String label;
  public List<Integer> getValues() { return values; }
  public void setValues(List<Integer> values) { this.values = values; }
  public String getLabel() { return label; }
  public void setLabel(String label) { this.label = label; }
}
''')
    write(work / 'src/main/java/fixture/model/SumResult.java', '''package fixture.model;
public record SumResult(String label, int total, int count) {}
''')
    write(work / 'src/main/java/fixture/Calculator.java', '''package fixture;
import fixture.model.SumRequest;
import fixture.model.SumResult;
import org.springframework.stereotype.Service;
@Service
public class Calculator {
  public SumResult summarize(SumRequest request) {
    int total = 0;
    for (int value : request.getValues()) total += value;
    return new SumResult(request.getLabel(), total, request.getValues().size());
  }
}
''')
    write(work / 'src/main/java/fixture/ApiController.java', '''package fixture;
import fixture.model.Echo;
import fixture.model.SumRequest;
import fixture.model.SumResult;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api")
public class ApiController {
  private final Calculator calculator;
  public ApiController(Calculator calculator) { this.calculator = calculator; }
  @GetMapping("/health")
  public String health() { return "OBFWEB-OK"; }
  @GetMapping("/echo/{msg}")
  public Echo echo(@PathVariable String msg) {
    return new Echo(msg, msg.length(), msg.toUpperCase());
  }
  @PostMapping("/sum")
  public SumResult sum(@RequestBody SumRequest request) { return calculator.summarize(request); }
}
''')
    write(work / 'src/main/java/fixture/Application.java', '''package fixture;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
@SpringBootApplication
public class Application {
  public static void main(String[] args) {
    System.setProperty("spring.main.banner-mode", "off");
    System.setProperty("logging.level.root", "WARN");
    if (args.length > 0) System.setProperty("server.port", args[0]);
    SpringApplication.run(Application.class, args);
    System.out.println("OBFWEB-LISTENING " + System.getProperty("server.port"));
    System.out.flush();
  }
}
''')


def http_get(url, timeout=15):
    with urllib.request.urlopen(url, timeout=timeout) as response:
        return response.status, response.read().decode('utf-8')


def http_post_json(url, payload, timeout=15):
    data = json.dumps(payload).encode('utf-8')
    request = urllib.request.Request(url, data=data, headers={'Content-Type': 'application/json'},
                                     method='POST')
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, response.read().decode('utf-8')


def probe(port):
    base = f'http://127.0.0.1:{port}/api'
    return {
        'health': http_get(f'{base}/health'),
        'echo': http_get(f'{base}/echo/hello'),
        'sum': http_post_json(f'{base}/sum', {'values': [3, 4, 5], 'label': 'demo'}),
    }


def launch_and_probe(classpath, main_class, label, timeout=120):
    port = free_port()
    process = subprocess.Popen([JAVA, '-cp', classpath, main_class, str(port)],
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
                if 'OBFWEB-LISTENING' in line:
                    ready = True
                    break
        if not ready:
            raise RuntimeError(f'[{label}] server did not report readiness:\n' + ''.join(captured[-40:]))
        time.sleep(0.5)
        return probe(port)
    finally:
        process.terminate()
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()


def obfuscate(original, output, dependencies, extra, report):
    command = [CLI, 'obfuscate', original, '--output', output,
               '--application-package', 'fixture', '--keep', 'fixture.Application',
               '--keep', 'fixture.model.**',
               # Spring MVC infers @PathVariable/@RequestParam names from the MethodParameters
               # attribute, which the default recipe strips; keep it (or name the bindings explicitly).
               '--keep-method-parameters',
               '--protection', 'strong', '--control-flow-mode', 'light',
               '--integer-arithmetic', '--call-indirection', '--verify-output',
               '--report', report, '--seed', '20261222']
    for dependency in dependencies:
        command.extend(['--classpath', dependency])
    command.extend(extra)
    run(command, timeout=600)


def main():
    parser = argparse.ArgumentParser(description='Spring Boot Web runtime compatibility check')
    parser.add_argument('--gradle-user-home',
                        default=os.environ.get('OBFARYN_COMPAT_GRADLE_HOME',
                                               str(ROOT / 'build/compat-gradle-home')))
    parser.add_argument('--pro-extension', default=None)
    parser.add_argument('--condition', action='append',
                        choices=['oss-strong', 'pro-plain', 'pro-encrypt'])
    parser.add_argument('--work-dir', default=None)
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

    conditions = arguments.condition or ['oss-strong', 'pro-plain']
    gradle_home = Path(arguments.gradle_user_home).resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)
    env = dict(os.environ, GRADLE_USER_HOME=str(gradle_home))

    import tempfile
    context = (tempfile.TemporaryDirectory(prefix='obfaryn-spring-web-')
               if not arguments.work_dir else None)
    work = Path(arguments.work_dir) if arguments.work_dir else Path(context.name)
    work.mkdir(parents=True, exist_ok=True)
    try:
        write_fixture(work)
        print(f'Building Spring Boot {BOOT_VERSION} web fixture (Gradle user home: {gradle_home}) ...')
        run([ROOT / 'gradlew', '-p', work, '--no-daemon', '-g', str(gradle_home),
             'jar', 'copyRuntimeClasspath'], timeout=1200, env=env)
        original = work / 'build/libs/obfaryn-spring-web-fixture.jar'
        dependencies = sorted((work / 'build/runtime').glob('*.jar'))
        if not original.is_file() or not dependencies:
            raise RuntimeError('fixture build did not produce the expected artifacts')
        dep_cp = os.pathsep.join(map(str, dependencies))

        print('Probing original server ...')
        baseline = launch_and_probe(f'{original}{os.pathsep}{dep_cp}',
                                    manifest_main_class(original), 'original')
        if baseline['health'] != (200, 'OBFWEB-OK'):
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
        print(f'Spring Boot Web {BOOT_VERSION}: embedded Tomcat, @RestController request mapping, '
              f'path/body params, Jackson HTTP conversion and transformed execution passed for '
              f'conditions: {", ".join(passed) if passed else "(none run)"}')
    finally:
        if context is not None:
            context.cleanup()


if __name__ == '__main__':
    main()
