#!/usr/bin/env python3
"""Build, transform, and execute a Jackson polymorphic round-trip program.

A focused realistic check for the other common reflective-serialization mechanism: Jackson
polymorphic type handling (``@JsonTypeInfo(use = Id.NAME)`` + ``@JsonSubTypes``) over a sealed-style
hierarchy, plus ``@JsonProperty`` renamed wire keys and a Java record. The program serializes a mixed
list and deserializes it back, asserting the round trip, and prints a deterministic marker. Each
transformed plain application JAR must print the same marker as the original.

The model package is kept (``--keep``). ``@JsonTypeInfo(use = Id.NAME)`` keeps the type id in a
string the obfuscator leaves resolvable, so the subtype *classes* may still be renamed; the check
documents that ``use = Id.CLASS``/``Id.MINIMAL_CLASS`` would instead embed the fully-qualified class
name as the type id and would not survive renaming.

Dependencies resolve into an isolated Gradle user home (default ``<repo>/build/compat-gradle-home``,
gitignored) so this never writes into ``~/.gradle``.
"""
import argparse
import os
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JACKSON_VERSION = '2.18.2'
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
    write(work / 'settings.gradle.kts', 'rootProject.name = "obfaryn-jackson-poly-fixture"\n')
    write(work / 'build.gradle.kts', f'''plugins {{ java }}
repositories {{ mavenCentral() }}
dependencies {{ implementation("com.fasterxml.jackson.core:jackson-databind:{JACKSON_VERSION}") }}
java {{ sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }}
tasks.withType<JavaCompile>().configureEach {{ options.release.set(17) }}
tasks.jar {{ manifest {{ attributes["Main-Class"] = "fixture.Main" }} }}
tasks.register<Copy>("copyRuntimeClasspath") {{
  from(configurations.runtimeClasspath); into(layout.buildDirectory.dir("runtime"))
}}
''')
    write(work / 'src/main/java/fixture/model/Shape.java', '''package fixture.model;
import com.fasterxml.jackson.annotation.*;
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
  @JsonSubTypes.Type(value = Circle.class, name = "circle"),
  @JsonSubTypes.Type(value = Rectangle.class, name = "rect"),
})
public abstract class Shape {
  public abstract double area();
}
''')
    write(work / 'src/main/java/fixture/model/Circle.java', '''package fixture.model;
import com.fasterxml.jackson.annotation.*;
public final class Circle extends Shape {
  @JsonProperty("r") private double radius;
  public Circle() {}
  public Circle(double radius) { this.radius = radius; }
  public double getRadius() { return radius; }
  public void setRadius(double radius) { this.radius = radius; }
  @Override public double area() { return Math.PI * radius * radius; }
}
''')
    write(work / 'src/main/java/fixture/model/Rectangle.java', '''package fixture.model;
import com.fasterxml.jackson.annotation.*;
public final class Rectangle extends Shape {
  @JsonProperty("w") private double width;
  @JsonProperty("h") private double height;
  public Rectangle() {}
  public Rectangle(double width, double height) { this.width = width; this.height = height; }
  public double getWidth() { return width; }
  public void setWidth(double width) { this.width = width; }
  public double getHeight() { return height; }
  public void setHeight(double height) { this.height = height; }
  @Override public double area() { return width * height; }
}
''')
    write(work / 'src/main/java/fixture/model/Drawing.java', '''package fixture.model;
import java.util.List;
public record Drawing(String name, List<Shape> shapes) {}
''')
    write(work / 'src/main/java/fixture/Main.java', '''package fixture;
import com.fasterxml.jackson.databind.ObjectMapper;
import fixture.model.*;
import java.util.List;
public class Main {
  public static void main(String[] args) throws Exception {
    ObjectMapper mapper = new ObjectMapper();
    Drawing drawing = new Drawing("demo", List.of(new Circle(2.0), new Rectangle(3.0, 4.0)));
    String json = mapper.writeValueAsString(drawing);
    Drawing back = mapper.readValue(json, Drawing.class);
    double total = 0;
    for (Shape shape : back.shapes()) total += shape.area();
    boolean typesOk = back.shapes().get(0) instanceof Circle && back.shapes().get(1) instanceof Rectangle;
    // area = pi*4 + 12 ; round to 4 dp for a stable marker
    System.out.printf("OBFJACKSON name=%s count=%d types=%b area=%.4f json=%s%n",
      back.name(), back.shapes().size(), typesOk, total, json);
  }
}
''')


def obfuscate(original, output, dependencies, extra, report):
    command = [CLI, 'obfuscate', original, '--output', output,
               '--application-package', 'fixture', '--keep', 'fixture.Main',
               '--keep', 'fixture.model.**',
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
    parser = argparse.ArgumentParser(description='Jackson polymorphic round-trip compatibility check')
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
    context = (tempfile.TemporaryDirectory(prefix='obfaryn-jackson-poly-')
               if not arguments.work_dir else None)
    work = Path(arguments.work_dir) if arguments.work_dir else Path(context.name)
    work.mkdir(parents=True, exist_ok=True)
    try:
        write_fixture(work)
        print(f'Building Jackson {JACKSON_VERSION} fixture (Gradle user home: {gradle_home}) ...')
        run([ROOT / 'gradlew', '-p', work, '--no-daemon', '-g', str(gradle_home),
             'jar', 'copyRuntimeClasspath'], timeout=1200, env=env)
        original = work / 'build/libs/obfaryn-jackson-poly-fixture.jar'
        dependencies = sorted((work / 'build/runtime').glob('*.jar'))
        if not original.is_file() or not dependencies:
            raise RuntimeError('fixture build did not produce the expected artifacts')
        dep_cp = os.pathsep.join(map(str, dependencies))

        baseline = run_jar(f'{original}{os.pathsep}{dep_cp}', manifest_main_class(original))
        if 'OBFJACKSON' not in baseline or 'types=true' not in baseline:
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
        print(f'Jackson {JACKSON_VERSION}: polymorphic @JsonTypeInfo(Id.NAME)/@JsonSubTypes, '
              f'@JsonProperty wire keys, record binding and transformed execution passed for '
              f'conditions: {", ".join(passed) if passed else "(none run)"}')
    finally:
        if context is not None:
            context.cleanup()


if __name__ == '__main__':
    main()
