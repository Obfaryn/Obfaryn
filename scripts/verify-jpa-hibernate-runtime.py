#!/usr/bin/env python3
"""Build, transform, and execute a real JPA/Hibernate persistence program against H2.

A realistic persistence-layer check: Hibernate ORM bootstraps an in-memory H2 database, generates
the schema from an ``@Entity`` (so column names follow the entity's own fields), persists rows, reads
one back by primary key, and runs a JPQL query that names the entity and a property. Each transformed
plain application JAR must print the same marker as the original.

The entity package is kept (``--keep``). Two things the check documents by keeping the entity:
  * Hibernate reads and writes entity state reflectively and builds its mapping from the entity class;
    keeping the entity keeps the mapping self-consistent (its generated DDL follows whatever field
    names survive).
  * JPQL/HQL names the entity by its (default) simple class name and names properties as strings
    (``from Customer where name = :n``). Those strings decrypt back to the original text at runtime,
    so they only resolve when the entity class and property names are kept. Use the JPA Criteria/
    metamodel API, or keep the entities, if you rename them.

Dependencies resolve into an isolated Gradle user home (default ``<repo>/build/compat-gradle-home``,
gitignored) so this never writes into ``~/.gradle``.
"""
import argparse
import os
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
HIBERNATE_VERSION = '6.6.4.Final'
H2_VERSION = '2.3.232'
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
    write(work / 'settings.gradle.kts', 'rootProject.name = "obfaryn-jpa-hibernate-fixture"\n')
    write(work / 'build.gradle.kts', f'''plugins {{ java }}
repositories {{ mavenCentral() }}
dependencies {{
  implementation("org.hibernate.orm:hibernate-core:{HIBERNATE_VERSION}")
  runtimeOnly("com.h2database:h2:{H2_VERSION}")
}}
java {{ sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }}
tasks.withType<JavaCompile>().configureEach {{ options.release.set(17) }}
tasks.jar {{ manifest {{ attributes["Main-Class"] = "fixture.Main" }} }}
tasks.register<Copy>("copyRuntimeClasspath") {{
  from(configurations.runtimeClasspath); into(layout.buildDirectory.dir("runtime"))
}}
''')
    write(work / 'src/main/java/fixture/model/Customer.java', '''package fixture.model;
import jakarta.persistence.*;
@Entity
@Table(name = "customers")
public class Customer {
  @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
  private String name;
  private String email;
  protected Customer() {}
  public Customer(String name, String email) { this.name = name; this.email = email; }
  public Long getId() { return id; }
  public String getName() { return name; }
  public String getEmail() { return email; }
}
''')
    write(work / 'src/main/java/fixture/Main.java', '''package fixture;
import fixture.model.Customer;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;

public class Main {
  public static void main(String[] args) {
    Configuration cfg = new Configuration()
      .addAnnotatedClass(Customer.class)
      .setProperty("hibernate.connection.url", "jdbc:h2:mem:obftest;DB_CLOSE_DELAY=-1")
      .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
      .setProperty("hibernate.connection.username", "sa")
      .setProperty("hibernate.connection.password", "")
      .setProperty("hibernate.hbm2ddl.auto", "create")
      .setProperty("hibernate.show_sql", "false");
    try (SessionFactory sf = cfg.buildSessionFactory()) {
      sf.inTransaction(s -> {
        s.persist(new Customer("Ada", "ada@example.com"));
        s.persist(new Customer("Alan", "alan@example.com"));
      });
      Customer byId = sf.fromTransaction(s -> s.find(Customer.class, 1L));
      List<Customer> jpql = sf.fromTransaction(s ->
        s.createQuery("from Customer where name = :n", Customer.class)
         .setParameter("n", "Alan").getResultList());
      long total = sf.fromTransaction(s ->
        s.createQuery("select count(c) from Customer c", Long.class).getSingleResult());
      System.out.printf("OBFJPA byId=%s jpql=%d first=%s total=%d%n",
        byId.getName(), jpql.size(), jpql.get(0).getEmail(), total);
    }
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
    return run([JAVA, '-cp', classpath, main_class], timeout=90)


def main():
    parser = argparse.ArgumentParser(description='JPA/Hibernate + H2 runtime compatibility check')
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
    context = (tempfile.TemporaryDirectory(prefix='obfaryn-jpa-hibernate-')
               if not arguments.work_dir else None)
    work = Path(arguments.work_dir) if arguments.work_dir else Path(context.name)
    work.mkdir(parents=True, exist_ok=True)
    try:
        write_fixture(work)
        print(f'Building Hibernate {HIBERNATE_VERSION} + H2 {H2_VERSION} fixture '
              f'(Gradle user home: {gradle_home}) ...')
        run([ROOT / 'gradlew', '-p', work, '--no-daemon', '-g', str(gradle_home),
             'jar', 'copyRuntimeClasspath'], timeout=1200, env=env)
        original = work / 'build/libs/obfaryn-jpa-hibernate-fixture.jar'
        dependencies = sorted((work / 'build/runtime').glob('*.jar'))
        if not original.is_file() or not dependencies:
            raise RuntimeError('fixture build did not produce the expected artifacts')
        dep_cp = os.pathsep.join(map(str, dependencies))

        baseline = run_jar(f'{original}{os.pathsep}{dep_cp}', manifest_main_class(original))
        if 'OBFJPA' not in baseline:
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
        print(f'Hibernate {HIBERNATE_VERSION} + H2 {H2_VERSION}: schema generation, persist, '
              f'find-by-id, JPQL entity+property query and transformed execution passed for '
              f'conditions: {", ".join(passed) if passed else "(none run)"}')
    finally:
        if context is not None:
            context.cleanup()


if __name__ == '__main__':
    main()
