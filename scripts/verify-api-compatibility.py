#!/usr/bin/env python3
"""Guard the public extension SPI against accidental breaking changes between releases.

External recipes, platform providers and the paid tier compile against Obfaryn's SPI modules
(obfaryn-api, obfaryn-annotations, obfaryn-transformer, obfaryn-bytecode). A rename, dropped member, reduced
visibility or changed descriptor in any of them silently breaks every such consumer at their next
build. This downloads each module's baseline (a released version) from the self-hosted release
repositories (Maven Central as a fallback), builds the current working tree's jar of the same
module, and runs `obfaryn abi-diff` between them; a breaking change in any module fails the check
(non-zero exit), for use as a pre-release / CI gate.

`abi-diff` compares the raw public/protected, non-synthetic surface, which for these un-obfuscated
library jars is exactly their source-visible API. Added members are reported but are not breaking.

This is a NETWORKED check and it builds the project. Requires JDK 21 and Python 3.

Usage:
  scripts/verify-api-compatibility.py [--baseline X.Y.Z] [--repo URL]... [--json]

  --baseline  Released version to compare against (default: the latest `v*` git tag that is not
              listed in scripts/yanked-releases.txt). An explicit value is used as given.
  --repo      Maven base URL to try first when fetching the baseline, before the built-in
              self-hosted repositories and Maven Central; repeatable.
  --json      Pass through to abi-diff for machine-readable per-module output.
"""
from __future__ import annotations

import argparse
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GROUP_PATH = "com/peco2282/obfaryn"
CENTRAL = "https://repo1.maven.org/maven2"
# Some release repositories sit behind a WAF (e.g. Cloudflare) that returns 403 for the
# default "Python-urllib/x.y" User-Agent, so the baseline read would fail on the UA string
# alone rather than on the artifact. Send a plain descriptive UA so the fetch is not blocked.
USER_AGENT = "obfaryn-abi-diff"
# Baseline download order. The self-hosted release repositories are tried FIRST, with Central as the
# final fallback. Maven Central (repo1) rate-limits shared CI runner IPs and routinely returns HTTP
# 429 for the baseline read, failing this gate on an unrelated infrastructure hiccup rather than a
# real SPI break; the self-hosted mirrors publish every release tag (see publish.yml) and are not
# rate-limited, so they are the reliable source. Central still backstops a self-hosted outage. Any
# repo whose host is unreachable or returns a non-404 is simply skipped to the next one.
SELF_HOSTED_REPOS = [
    "https://maven.obfaryn.com/maven-releases",
    "https://maven.peco2282.com/maven-releases",
]
# The SPI a downstream consumer (external provider / Obfaryn-Pro) compiles against.
MODULES = ["obfaryn-api", "obfaryn-annotations", "obfaryn-transformer", "obfaryn-bytecode"]
# Stamp the working-tree build with a distinctive version so its jar is unambiguous even when
# build/libs holds leftovers from many past versions (abi-diff ignores the version in the name).
CURRENT_VERSION = "abidiff-working-tree"
LAUNCHER = ROOT / "obfaryn-cli/build/install/obfaryn/bin" / ("obfaryn.bat" if sys.platform.startswith("win") else "obfaryn")


def run(args, cwd=None):
    result = subprocess.run(list(map(str, args)), cwd=cwd, capture_output=True, text=True)
    if result.returncode:
        raise RuntimeError(f"Command failed: {args}\n{result.stdout}{result.stderr}")
    return result.stdout


def working_tree_version() -> str:
    for line in (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines():
        if line.strip().startswith("releaseVersion="):
            return line.split("=", 1)[1].strip()
    raise SystemExit("releaseVersion not found in gradle.properties")


def version_key(version: str):
    """Orders released versions, with a pre-release below its own release (1.1.0-RC1 < 1.1.0)."""
    core, _, pre = version.partition("-")
    nums = tuple(int(part) for part in core.split(".") if part.isdigit())
    if not pre:
        return (nums, 1, ())
    tokens = tuple((0, int(t)) if t.isdigit() else (1, t) for t in pre.replace(".", "-").split("-"))
    return (nums, 0, tokens)


def yanked_versions() -> set[str]:
    """Versions that must not be chosen as the automatic baseline (scripts/yanked-releases.txt).

    A yanked release's published SPI is known-aberrant and has been superseded by a later release
    that restores the prior contract, so comparing against it would misreport that intended
    reversion as a breaking change. This affects only automatic selection; an explicit --baseline
    is honored as given.
    """
    path = ROOT / "scripts" / "yanked-releases.txt"
    if not path.is_file():
        return set()
    yanked = set()
    for line in path.read_text(encoding="utf-8").splitlines():
        entry = line.split("#", 1)[0].strip().lstrip("v")
        if entry:
            yanked.add(entry)
    return yanked


def latest_tag_version() -> str:
    # The baseline is the newest release STRICTLY OLDER than the working tree, not merely the newest
    # tag. At release time the tag being released (e.g. v1.7.3 on the "Bump to 1.7.3" commit) is the
    # newest tag, but its artifacts are not on Maven Central yet; comparing against it is both wrong
    # (a version against itself) and unresolvable. Excluding the current version keeps the gate
    # correct whether it runs before or after the release tag is created. Yanked releases are also
    # excluded so an intended reversion of a bad release is not misread as a break (see
    # yanked_versions and scripts/yanked-releases.txt).
    current = version_key(working_tree_version())
    yanked = yanked_versions()
    tags = run(["git", "-C", ROOT, "tag", "--list", "v*", "--sort=-v:refname"]).splitlines()
    older = [tag.strip().lstrip("v") for tag in tags if tag.strip()]
    older = [version for version in older if version_key(version) < current and version not in yanked]
    if not older:
        raise SystemExit(
            "No non-yanked v* git tag older than the working-tree version; pass --baseline explicitly."
        )
    return max(older, key=version_key)


def _retry_after_seconds(error: urllib.error.HTTPError) -> float | None:
    """The server's Retry-After, in seconds, capped so a hostile value cannot stall CI."""
    header = error.headers.get("Retry-After") if error.headers else None
    if not header:
        return None
    try:
        return min(float(header), 60.0)
    except ValueError:
        return None  # HTTP-date form: fall back to the computed backoff instead of parsing it


def fetch(url: str, *, timeout: int = 60, attempts: int = 5) -> bytes:
    """GET url, retrying a 429 (Maven Central rate limit) or a transient 5xx/connection error
    with exponential backoff, honoring Retry-After when the server sends it."""
    delay = 2.0
    for attempt in range(1, attempts + 1):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(request, timeout=timeout) as response:
                return response.read()
        except urllib.error.HTTPError as error:
            retryable = error.code == 429 or 500 <= error.code < 600
            if not retryable or attempt == attempts:
                raise
            wait = _retry_after_seconds(error) or delay
            print(f"  {url} -> HTTP {error.code}; retrying in {wait:.0f}s "
                  f"(attempt {attempt}/{attempts - 1})", file=sys.stderr)
        except urllib.error.URLError as error:
            if attempt == attempts:
                raise
            wait = delay
            print(f"  {url} -> {error.reason}; retrying in {wait:.0f}s "
                  f"(attempt {attempt}/{attempts - 1})", file=sys.stderr)
        time.sleep(wait)
        delay = min(delay * 2, 30.0)
    raise RuntimeError(f"unreachable: exhausted retries for {url}")  # defensive


def download_baseline(module: str, version: str, repos, into: Path) -> Path:
    name = f"{module}-{version}.jar"
    dest = into / name
    errors = []
    # A module added since the baseline release has no jar at that version in any repo; every
    # attempt is a plain 404. That is not a failure -- there is simply nothing to diff yet, so
    # return None and let the caller skip it. Any other error (network, 5xx) is still fatal.
    only_not_found = True
    for base in [r.rstrip("/") for r in repos] + [CENTRAL]:
        url = f"{base}/{GROUP_PATH}/{module}/{version}/{name}"
        # Central is the patient fallback for its own 429s; a self-hosted/explicit mirror that is
        # unreachable should fail over quickly rather than burn the full backoff before the next one.
        attempts = 5 if base == CENTRAL else 2
        try:
            dest.write_bytes(fetch(url, timeout=60, attempts=attempts))
            return dest
        except urllib.error.HTTPError as error:
            errors.append(f"{url} -> {error}")
            if error.code != 404:
                only_not_found = False
        except urllib.error.URLError as error:
            errors.append(f"{url} -> {error}")
            only_not_found = False
    if only_not_found:
        return None
    raise SystemExit(f"Could not fetch baseline {name}:\n  " + "\n  ".join(errors))


def built_jar(module: str) -> Path:
    jar = ROOT / module / "build" / "libs" / f"{module}-{CURRENT_VERSION}.jar"
    if not jar.is_file():
        raise RuntimeError(f"Expected built jar {jar}; did the :{module}:jar task run?")
    return jar


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--baseline", default=None)
    parser.add_argument("--repo", action="append", default=[], metavar="URL")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()
    baseline = args.baseline or latest_tag_version()

    gradlew = ROOT / ("gradlew.bat" if sys.platform.startswith("win") else "gradlew")
    build_tasks = [f":{m}:jar" for m in MODULES] + [":obfaryn-cli:installDist"]
    run([gradlew, *build_tasks, f"-PreleaseVersion={CURRENT_VERSION}", "-q"], cwd=ROOT)

    breaking = []
    with tempfile.TemporaryDirectory(prefix="obfaryn-api-baseline-") as temp:
        into = Path(temp)
        # Explicit --repo overrides take precedence, then the self-hosted mirrors, then (inside
        # download_baseline) Central as the final fallback.
        repos = args.repo + SELF_HOSTED_REPOS
        skipped = []
        for module in MODULES:
            old = download_baseline(module, baseline, repos, into)
            if old is None:
                print(f"=== {module}: no baseline at {baseline} (new module); skipping ===")
                skipped.append(module)
                continue
            current = built_jar(module)
            cmd = [LAUNCHER, "abi-diff", "--old", old, current]
            if args.json:
                cmd.append("--json")
            result = subprocess.run(list(map(str, cmd)), capture_output=True, text=True)
            label = f"{module}: {baseline} -> working tree"
            print(f"=== {label} ===")
            print(result.stdout.strip() or "(no differences)")
            # abi-diff exits 0 (compatible) or 1 (breaking) and always writes its report to
            # stdout; any other exit, or exit 1 with no stdout report, is a crash, not a verdict.
            # stderr on a clean run is JVM/launcher noise and must not abort the whole check.
            if result.returncode == 0:
                if result.stderr.strip():
                    print(f"warning: abi-diff wrote to stderr for {module} (ignored on success):\n{result.stderr.strip()}",
                          file=sys.stderr)
            elif result.returncode == 1 and result.stdout.strip():
                breaking.append(module)
            else:
                raise RuntimeError(f"abi-diff crashed for {module} (exit {result.returncode}):\n{result.stderr}")

    if breaking:
        print(f"\nBreaking SPI change(s) vs {baseline} in: {', '.join(breaking)}", file=sys.stderr)
        return 1
    checked = [m for m in MODULES if m not in skipped]
    print(f"\nNo breaking SPI changes vs {baseline} in {', '.join(checked)}.")
    if skipped:
        print(f"Skipped (no baseline at {baseline} yet): {', '.join(skipped)}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
