#!/usr/bin/env python3
"""Build, transform, and execute a Kotlin coroutines / Flow pipeline program.

Unlike the serialization and framework checks, this one carries no reflection and keeps nothing but
the entry point, so it stresses the obfuscator's handling of the heavy synthetic machinery the Kotlin
compiler generates for ``suspend`` functions and ``Flow``: ``invokeSuspend`` state machines,
``SuspendLambda``/``ContinuationImpl`` subclasses, label-switch dispatch, and structured concurrency
(``coroutineScope``, ``async``/``await``, channels). The program runs a flow pipeline with operators,
fan-out ``async`` work, and a producer/consumer channel, then prints a deterministic aggregate. Each
transformed plain application JAR must print the same line as the original.

Dependencies resolve into an isolated Gradle user home (default ``<repo>/build/compat-gradle-home``,
gitignored) so this never writes into ``~/.gradle``.
"""
import argparse
import os
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KOTLIN_VERSION = '2.2.0'
COROUTINES_VERSION = '1.9.0'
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


def manifest_main_class(jar):
    with zipfile.ZipFile(jar) as archive:
        manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8')
    for line in manifest.splitlines():
        key, separator, value = line.partition(':')
        if separator and key.strip() == 'Main-Class':
            return value.strip()
    raise RuntimeError(f'no Main-Class in manifest of {jar}')


def write_fixture(work):
    write(work / 'settings.gradle.kts', 'rootProject.name = "obfaryn-coroutines-fixture"\n')
    write(work / 'build.gradle.kts', f'''plugins {{ kotlin("jvm") version "{KOTLIN_VERSION}" }}
repositories {{ mavenCentral() }}
dependencies {{
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:{COROUTINES_VERSION}")
}}
kotlin {{ jvmToolchain(21) }}
tasks.jar {{ manifest {{ attributes["Main-Class"] = "fixture.MainKt" }} }}
tasks.register<Copy>("copyRuntimeClasspath") {{
  from(configurations.runtimeClasspath); into(layout.buildDirectory.dir("runtime"))
}}
''')
    write(work / 'src/main/kotlin/fixture/Main.kt', '''package fixture

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

suspend fun square(x: Int): Int {
  delay(1)
  return x * x
}

fun numbers(): Flow<Int> = flow {
  for (i in 1..10) {
    delay(1)
    emit(i)
  }
}

suspend fun pipeline(): Int = coroutineScope {
  // Flow with operators: keep evens, square them (suspending), sum via fold.
  val flowSum = numbers()
    .filter { it % 2 == 0 }
    .map { square(it) }
    .fold(0) { acc, v -> acc + v }

  // Fan-out async work, structured concurrency.
  val asyncSum = (1..8).map { n -> async { square(n) } }.awaitAll().sum()

  // Producer/consumer channel.
  val channel = Channel<Int>()
  launch {
    for (i in 1..5) channel.send(i * 10)
    channel.close()
  }
  var channelSum = 0
  for (v in channel) channelSum += v

  flowSum + asyncSum + channelSum
}

fun main() = runBlocking {
  val result = pipeline()
  // flowSum = 4+16+36+64+100 = 220 ; asyncSum = 1+4+9+16+25+36+49+64 = 204 ; channelSum = 150
  println("OBFCOROUTINES result=$result")
}
''')


def obfuscate(original, output, dependencies, extra, report):
    command = [CLI, 'obfuscate', original, '--output', output,
               '--application-package', 'fixture', '--keep', 'fixture.MainKt',
               '--protection', 'strong', '--control-flow-mode', 'light',
               '--integer-arithmetic', '--call-indirection', '--verify-output',
               '--report', report, '--seed', '20261222']
    for dependency in dependencies:
        command.extend(['--classpath', dependency])
    command.extend(extra)
    run(command, timeout=600)


def run_jar(classpath, main_class):
    return run([JAVA, '-Xverify:all', '-cp', classpath, main_class], timeout=60)


def main():
    parser = argparse.ArgumentParser(description='Kotlin coroutines/Flow compatibility check')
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

    conditions = arguments.condition or ['oss-strong', 'pro-plain', 'pro-encrypt']
    gradle_home = Path(arguments.gradle_user_home).resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)
    env = dict(os.environ, GRADLE_USER_HOME=str(gradle_home))

    import tempfile
    context = (tempfile.TemporaryDirectory(prefix='obfaryn-coroutines-')
               if not arguments.work_dir else None)
    work = Path(arguments.work_dir) if arguments.work_dir else Path(context.name)
    work.mkdir(parents=True, exist_ok=True)
    try:
        write_fixture(work)
        print(f'Building Kotlin {KOTLIN_VERSION} + coroutines {COROUTINES_VERSION} fixture '
              f'(Gradle user home: {gradle_home}) ...')
        run([ROOT / 'gradlew', '-p', work, '--no-daemon', '-g', str(gradle_home),
             'jar', 'copyRuntimeClasspath'], timeout=1200, env=env)
        original = work / 'build/libs/obfaryn-coroutines-fixture.jar'
        dependencies = sorted((work / 'build/runtime').glob('*.jar'))
        if not original.is_file() or not dependencies:
            raise RuntimeError('fixture build did not produce the expected artifacts')
        dep_cp = os.pathsep.join(map(str, dependencies))

        baseline = run_jar(f'{original}{os.pathsep}{dep_cp}', manifest_main_class(original))
        if 'OBFCOROUTINES result=574' not in baseline:
            raise AssertionError(f'unexpected original output (expected result=574): {baseline}')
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
            print(f'Transforming + running [{condition}] ...')
            obfuscate(original, output, dependencies, extra, report)
            result = run_jar(f'{output}{os.pathsep}{dep_cp}', manifest_main_class(output))
            if result != baseline:
                raise AssertionError(f'[{condition}] output mismatch\n'
                                     f'  expected {baseline}\n  actual   {result}')
            passed.append(condition)
            print(f'  [{condition}] OK (output identical to original)')

        print()
        print(f'Kotlin coroutines {COROUTINES_VERSION}: suspend state machines, Flow operators, '
              f'async/await structured concurrency, channels and transformed execution passed for '
              f'conditions: {", ".join(passed) if passed else "(none run)"}')
    finally:
        if context is not None:
            context.cleanup()


if __name__ == '__main__':
    main()
