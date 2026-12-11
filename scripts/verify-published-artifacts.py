#!/usr/bin/env python3
"""Smoke-test the PUBLISHED Maven artifacts of a release from a real repository.

A throwaway Gradle project (built with this repo's own pinned wrapper) declares the published
coordinates at the given version from Maven Central -- the same ones a consumer such as
Obfaryn-Pro depends on -- resolves them, compiles a tiny Java consumer against the API, and runs
it so the published classes actually load. It catches the failure mode where a tagged release
exists but its artifacts are not resolvable yet (e.g. `obfaryn-transformer:<version>` not found),
which no local or classpath-JAR check can see.

This is a NETWORKED check: it downloads from the repository. Run it separately from the build,
after a release has been published. Requires JDK 21 and Python 3.

Usage:
  scripts/verify-published-artifacts.py [--version X.Y.Z] [--repo URL]...

  --version  Release to resolve (default: releaseVersion in gradle.properties).
  --repo     Extra Maven repository URL to try before Maven Central; repeatable. Use it to smoke
             -test the self-hosted release repository, or a Central Portal staging URL.
"""
import argparse
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GROUP = "com.peco2282.obfaryn"
# The coordinates a downstream consumer (Obfaryn-Pro) compiles against. obfaryn-standard pulls
# obfaryn-core/-transformer/-api transitively, but transformer is listed explicitly so its own POM
# and JAR must resolve -- that is the artifact a past consumer build could not find.
COORDINATES = ["obfaryn-standard", "obfaryn-transformer", "obfaryn-api", "obfaryn-annotations", "obfaryn-bytecode"]
# Published classes, one per module above, loaded reflectively to prove the JARs are usable.
PROBE_CLASSES = [
    "com.peco2282.obfaryn.core.Obfuscator",                       # obfaryn-standard
    "com.peco2282.obfaryn.core.transformer.VirtualizationTransformer",  # obfaryn-transformer
    "com.peco2282.obfaryn.api.transformer.StandardPassIds",       # obfaryn-api
    "com.peco2282.obfaryn.bytecode.asm.InstructionBuilder",       # obfaryn-bytecode
    "org.objectweb.asm.ClassReader",                              # a transitive dependency
]


def default_version() -> str:
    text = (ROOT / "gradle.properties").read_text(encoding="utf-8")
    match = re.search(r"^releaseVersion=(.+)$", text, re.MULTILINE)
    if not match:
        raise SystemExit("Could not read releaseVersion from gradle.properties")
    return match.group(1).strip()


def run(args, cwd=None):
    result = subprocess.run(list(map(str, args)), cwd=cwd, capture_output=True, text=True)
    if result.returncode:
        raise RuntimeError(f"Command failed: {args}\n{result.stdout}{result.stderr}")
    return result.stdout


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--version", default=None)
    parser.add_argument("--repo", action="append", default=[], metavar="URL")
    args = parser.parse_args()
    version = args.version or default_version()

    repos = "".join(f'    maven {{ url = uri("{url}") }}\n' for url in args.repo) + "    mavenCentral()\n"
    deps = "".join(f'    implementation("{GROUP}:{coord}:{version}")\n' for coord in COORDINATES)
    probes = "".join(f'      Class.forName("{name}");\n' for name in PROBE_CLASSES)

    with tempfile.TemporaryDirectory(prefix="obfaryn-published-") as temp:
        work = Path(temp)
        # Reuse this repo's pinned wrapper so resolution happens with a known Gradle version.
        for item in ("gradlew", "gradlew.bat"):
            src = ROOT / item
            if src.exists():
                dst = work / item
                shutil.copy2(src, dst)
                dst.chmod(0o755)
        shutil.copytree(ROOT / "gradle" / "wrapper", work / "gradle" / "wrapper")

        (work / "settings.gradle.kts").write_text('rootProject.name = "obfaryn-published-smoke"\n', encoding="utf-8")
        (work / "build.gradle.kts").write_text(
            "plugins {\n  java\n  application\n}\n"
            f"repositories {{\n{repos}}}\n"
            f"dependencies {{\n{deps}}}\n"
            'application {\n  mainClass.set("smoke.Main")\n}\n',
            encoding="utf-8")
        main_src = work / "src" / "main" / "java" / "smoke" / "Main.java"
        main_src.parent.mkdir(parents=True)
        main_src.write_text(
            "package smoke;\n"
            "public final class Main {\n"
            "  public static void main(String[] args) throws Exception {\n"
            f"{probes}"
            '    System.out.println("published-artifacts-ok");\n'
            "  }\n"
            "}\n",
            encoding="utf-8")

        launcher = work / ("gradlew.bat" if sys.platform.startswith("win") else "gradlew")
        output = run([launcher, "run", "-q", "--console=plain", "--no-daemon"], cwd=work)
        if "published-artifacts-ok" not in output:
            raise AssertionError(f"Consumer run did not confirm resolution:\n{output}")

    source = args.repo[0] if args.repo else "Maven Central"
    print(f"Published artifacts for {version} resolve from {source} and load: "
          f"{', '.join(COORDINATES)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
