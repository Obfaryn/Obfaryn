#!/usr/bin/env python3
"""Build, transform, and execute a real gRPC service (in-process transport).

gRPC is the dominant RPC layer for JVM microservices. This check compiles a service ``.proto`` with
``protoc`` and the gRPC Java plugin, implements the generated service base, and makes real unary and
server-streaming calls over gRPC's in-process transport (no Netty, no ports — deterministic). Each
transformed plain application JAR must print the same marker as the original.

Two things it exercises together:
  * The generated protobuf + gRPC stub package is kept (``--keep``) — generated descriptors, the
    service descriptor, and the method marshallers are renamer-fragile.
  * The hand-written service *implementation* is obfuscated. It extends the generated (kept)
    ``...ImplBase`` and overrides its RPC methods, so this confirms the renamer keeps an override of a
    kept supertype method aligned with the method it overrides (otherwise dispatch would break).

``protoc``, the gRPC plugin and all dependencies resolve into an isolated Gradle user home (default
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
GRPC_VERSION = '1.68.1'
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
    write(work / 'settings.gradle.kts', 'rootProject.name = "obfaryn-grpc-fixture"\n')
    write(work / 'build.gradle.kts', f'''plugins {{
  java
  id("com.google.protobuf") version "{PROTOBUF_PLUGIN_VERSION}"
}}
repositories {{ mavenCentral() }}
dependencies {{
  implementation("com.google.protobuf:protobuf-java:{PROTOBUF_VERSION}")
  implementation("io.grpc:grpc-protobuf:{GRPC_VERSION}")
  implementation("io.grpc:grpc-stub:{GRPC_VERSION}")
  implementation("io.grpc:grpc-inprocess:{GRPC_VERSION}")
  compileOnly("org.apache.tomcat:annotations-api:6.0.53")
}}
java {{ sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }}
tasks.withType<JavaCompile>().configureEach {{ options.release.set(17) }}
protobuf {{
  protoc {{ artifact = "com.google.protobuf:protoc:{PROTOBUF_VERSION}" }}
  plugins {{ create("grpc") {{ artifact = "io.grpc:protoc-gen-grpc-java:{GRPC_VERSION}" }} }}
  generateProtoTasks {{ all().forEach {{ it.plugins {{ create("grpc") {{}} }} }} }}
}}
tasks.jar {{ manifest {{ attributes["Main-Class"] = "fixture.Main" }} }}
tasks.register<Copy>("copyRuntimeClasspath") {{
  from(configurations.runtimeClasspath); into(layout.buildDirectory.dir("runtime"))
}}
''')
    write(work / 'src/main/proto/greeter.proto', '''syntax = "proto3";
package greeter;
option java_package = "fixture.proto";
option java_multiple_files = true;

message GreetRequest { string name = 1; int32 repeat = 2; }
message GreetReply { string message = 1; }

service Greeter {
  rpc Greet (GreetRequest) returns (GreetReply);
  rpc GreetMany (GreetRequest) returns (stream GreetReply);
}
''')
    write(work / 'src/main/java/fixture/GreeterService.java', '''package fixture;
import fixture.proto.GreetReply;
import fixture.proto.GreetRequest;
import fixture.proto.GreeterGrpc;
import io.grpc.stub.StreamObserver;

public class GreeterService extends GreeterGrpc.GreeterImplBase {
  @Override
  public void greet(GreetRequest request, StreamObserver<GreetReply> responseObserver) {
    responseObserver.onNext(GreetReply.newBuilder()
      .setMessage("Hello, " + request.getName()).build());
    responseObserver.onCompleted();
  }

  @Override
  public void greetMany(GreetRequest request, StreamObserver<GreetReply> responseObserver) {
    int times = Math.max(1, request.getRepeat());
    for (int i = 1; i <= times; i++) {
      responseObserver.onNext(GreetReply.newBuilder()
        .setMessage("Hi#" + i + " " + request.getName()).build());
    }
    responseObserver.onCompleted();
  }
}
''')
    write(work / 'src/main/java/fixture/Main.java', '''package fixture;
import fixture.proto.GreetReply;
import fixture.proto.GreetRequest;
import fixture.proto.GreeterGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import java.util.Iterator;

public class Main {
  public static void main(String[] args) throws Exception {
    String serverName = "obfaryn-grpc";
    Server server = InProcessServerBuilder.forName(serverName)
      .directExecutor().addService(new GreeterService()).build().start();
    ManagedChannel channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
    try {
      GreeterGrpc.GreeterBlockingStub stub = GreeterGrpc.newBlockingStub(channel);
      GreetReply reply = stub.greet(GreetRequest.newBuilder().setName("Ada").build());
      Iterator<GreetReply> stream = stub.greetMany(
        GreetRequest.newBuilder().setName("Bob").setRepeat(3).build());
      StringBuilder streamed = new StringBuilder();
      int count = 0;
      while (stream.hasNext()) { streamed.append(stream.next().getMessage()).append('|'); count++; }
      System.out.printf("OBFGRPC unary=%s streamCount=%d streamed=%s%n",
        reply.getMessage(), count, streamed);
    } finally {
      channel.shutdownNow();
      server.shutdownNow();
    }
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
    return run([JAVA, '-cp', classpath, main_class], timeout=60)


def main():
    parser = argparse.ArgumentParser(description='gRPC (in-process) compatibility check')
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
    context = (tempfile.TemporaryDirectory(prefix='obfaryn-grpc-')
               if not arguments.work_dir else None)
    work = Path(arguments.work_dir) if arguments.work_dir else Path(context.name)
    work.mkdir(parents=True, exist_ok=True)
    try:
        write_fixture(work)
        print(f'Building gRPC {GRPC_VERSION} fixture (Gradle user home: {gradle_home}) ...')
        run([ROOT / 'gradlew', '-p', work, '--no-daemon', '-g', str(gradle_home),
             'jar', 'copyRuntimeClasspath'], timeout=1200, env=env)
        original = work / 'build/libs/obfaryn-grpc-fixture.jar'
        dependencies = sorted((work / 'build/runtime').glob('*.jar'))
        if not original.is_file() or not dependencies:
            raise RuntimeError('fixture build did not produce the expected artifacts')
        dep_cp = os.pathsep.join(map(str, dependencies))

        baseline = run_jar(f'{original}{os.pathsep}{dep_cp}', manifest_main_class(original))
        if 'OBFGRPC' not in baseline or 'streamCount=3' not in baseline:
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
        print(f'gRPC {GRPC_VERSION}: generated stubs, service impl override, unary + server-streaming '
              f'calls over the in-process transport and transformed execution passed for conditions: '
              f'{", ".join(passed) if passed else "(none run)"}')
    finally:
        if context is not None:
            context.cleanup()


if __name__ == '__main__':
    main()
