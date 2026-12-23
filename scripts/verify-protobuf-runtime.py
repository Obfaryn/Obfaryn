#!/usr/bin/env python3
"""Build, transform, and execute a Protocol Buffers (protobuf-java) round-trip program.

Protobuf is the wire format under gRPC, many event buses, and countless service APIs. The compiler
(`protoc`) generates message classes whose serialization is driven by generated descriptors and
reflective field accessors keyed on the declared field names/numbers. This check builds a ``.proto``,
generates the Java classes, serializes a nested message to bytes, parses it back, and prints a
deterministic marker. Each transformed plain application JAR must print the same marker as the
original.

The generated protobuf package is kept (``--keep``) — the standard remedy, since the generated
descriptor/reflection machinery is renamer-fragile — while the hand-written ``fixture`` driver is
obfuscated. ``protoc`` and all dependencies resolve into an isolated Gradle user home (default
``<repo>/build/compat-gradle-home``, gitignored) so this never writes into ``~/.gradle``.
"""
import argparse
import os
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PROTOBUF_VERSION = '3.25.5'
PROTOBUF_PLUGIN_VERSION = '0.9.4'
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
    write(work / 'settings.gradle.kts', 'rootProject.name = "obfaryn-protobuf-fixture"\n')
    write(work / 'build.gradle.kts', f'''plugins {{
  java
  id("com.google.protobuf") version "{PROTOBUF_PLUGIN_VERSION}"
}}
repositories {{ mavenCentral() }}
dependencies {{ implementation("com.google.protobuf:protobuf-java:{PROTOBUF_VERSION}") }}
java {{ sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }}
tasks.withType<JavaCompile>().configureEach {{ options.release.set(17) }}
protobuf {{ protoc {{ artifact = "com.google.protobuf:protoc:{PROTOBUF_VERSION}" }} }}
tasks.jar {{ manifest {{ attributes["Main-Class"] = "fixture.Main" }} }}
tasks.register<Copy>("copyRuntimeClasspath") {{
  from(configurations.runtimeClasspath); into(layout.buildDirectory.dir("runtime"))
}}
''')
    write(work / 'src/main/proto/catalog.proto', '''syntax = "proto3";
package catalog;
option java_package = "fixture.proto";
option java_outer_classname = "CatalogProto";

message Item {
  string sku = 1;
  int32 quantity = 2;
  double price = 3;
}

message Order {
  string id = 1;
  repeated Item items = 2;
  map<string, string> attributes = 3;
}
''')
    write(work / 'src/main/java/fixture/Main.java', '''package fixture;
import com.google.protobuf.InvalidProtocolBufferException;
import fixture.proto.CatalogProto.Item;
import fixture.proto.CatalogProto.Order;

public class Main {
  public static void main(String[] args) throws InvalidProtocolBufferException {
    Order order = Order.newBuilder()
      .setId("order-1")
      .addItems(Item.newBuilder().setSku("A").setQuantity(2).setPrice(9.5).build())
      .addItems(Item.newBuilder().setSku("B").setQuantity(3).setPrice(4.0).build())
      .putAttributes("channel", "web")
      .build();
    byte[] bytes = order.toByteArray();
    Order back = Order.parseFrom(bytes);
    double total = 0;
    for (Item item : back.getItemsList()) total += item.getQuantity() * item.getPrice();
    System.out.printf("OBFPROTO id=%s items=%d total=%.2f channel=%s bytes=%d%n",
      back.getId(), back.getItemsCount(), total, back.getAttributesOrThrow("channel"), bytes.length);
  }
}
''')


def obfuscate(original, output, dependencies, extra, report):
    command = [CLI, 'obfuscate', original, '--output', output,
               '--application-package', 'fixture', '--keep', 'fixture.Main',
               '--keep', 'fixture.proto.**',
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
    parser = argparse.ArgumentParser(description='Protobuf round-trip compatibility check')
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
    context = (tempfile.TemporaryDirectory(prefix='obfaryn-protobuf-')
               if not arguments.work_dir else None)
    work = Path(arguments.work_dir) if arguments.work_dir else Path(context.name)
    work.mkdir(parents=True, exist_ok=True)
    try:
        write_fixture(work)
        print(f'Building protobuf {PROTOBUF_VERSION} fixture (Gradle user home: {gradle_home}) ...')
        run([ROOT / 'gradlew', '-p', work, '--no-daemon', '-g', str(gradle_home),
             'jar', 'copyRuntimeClasspath'], timeout=1200, env=env)
        original = work / 'build/libs/obfaryn-protobuf-fixture.jar'
        dependencies = sorted((work / 'build/runtime').glob('*.jar'))
        if not original.is_file() or not dependencies:
            raise RuntimeError('fixture build did not produce the expected artifacts')
        dep_cp = os.pathsep.join(map(str, dependencies))

        baseline = run_jar(f'{original}{os.pathsep}{dep_cp}', manifest_main_class(original))
        if 'OBFPROTO' not in baseline:
            raise AssertionError(f'unexpected original output: {baseline}')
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
        print(f'Protobuf {PROTOBUF_VERSION}: generated message classes, nested/repeated/map fields, '
              f'serialize + parse round trip and transformed execution passed for conditions: '
              f'{", ".join(passed) if passed else "(none run)"}')
    finally:
        if context is not None:
            context.cleanup()


if __name__ == '__main__':
    main()
