# Preparing a release

Build releases from the reviewed `main` branch using JDK 21 and the checked-in Gradle wrapper.
Keep local handoffs, mappings, reports and build outputs out of commits.

## Prepare the version and notes

1. Compare the changes with the previous release tag. Update `releaseVersion` in
   `gradle.properties`, the Obfaryn coordinates in both READMEs, and the matching version section
   in `CHANGELOG.md`. Do not update an application's own example `implementationVersion`.
2. Describe user-visible additions, changes, fixes and upgrade requirements. Check source and
   binary compatibility separately; Kotlin data-class constructor changes can require consumers
   of the embedding API to recompile even when source calls still compile.
3. Extract the exact text that will become the GitHub Release description:

   ```bash
   python3 -m unittest discover -s scripts/tests -p 'test_release_notes.py'
   python3 scripts/release-notes.py v1.2.0 --check-project-version --output build/release-notes.md
   ```

   The extractor rejects missing, duplicate or empty version sections. The project-version check
   rejects a tag that differs from `releaseVersion`. Release notes come from the reviewed section,
   without automatically appending commit-history notes.

## Validate the artifacts

```bash
bash gradlew build :obfaryn-cli:installDist :obfaryn-cli:distTar :obfaryn-cli:distZip
python3 scripts/verify-cli-distribution.py
python3 scripts/verify-custom-extension.py
python3 scripts/verify-apply-mapping.py
python3 scripts/verify-springboot-extension.py
python3 scripts/verify-mc-mod-extension.py
python3 scripts/verify-jpms-module.py
python3 scripts/verify-api-compatibility.py  # networked; SPI break vs the last release fails here
python3 scripts/verify-paper-live.py --accept-eula  # networked; real Paper server, needs JDK 21+ and your acceptance of the Mojang EULA
python3 scripts/report-summary.py --self-test
python3 scripts/residual-leak-scan.py --self-test
python3 scripts/strength-cost-card.py --self-test
python3 scripts/strength-evaluation-check.py --self-test
python3 -m unittest discover -s scripts/tests -p 'test_strength*.py'
```

The `api-compatibility` job in `.github/workflows/verification.yml` runs `verify-api-compatibility.py`
on every push and pull request, so an SPI break shows up before release. It is networked (Maven Central
baseline); a deliberate break needs `--baseline` or a new release to clear it.

Run these scripts with JDK 21 on `PATH`. Verify the generated distribution filenames and inspect
their contents. Test loading each newly shipped platform provider through the installed CLI.
Platform unit tests and stub-based extension fixtures do not establish live loader/server behavior.
Use the documented public-project, framework-runtime and JVM-matrix checks when relevant to the
changes; record their actual scope rather than treating local tests as remote CI results.

## Publish after approval

Commit the preparation and wait for the verification workflow on the intended release commit.
Create and push the matching `v<version>` tag only when release publication is authorized:
tag pushes trigger `.github/workflows/release.yml`, which publishes the CLI archives and reviewed
Changelog section. The new workflow requires the tagged checkout to contain `scripts/release-notes.py`.
Rebuilding an older tag that predates the script requires its original release workflow.

When `release.yml` finishes successfully for the tag, the separate Maven Central workflow
(`.github/workflows/publish.yml`) runs automatically: it chains off that completion with a
`workflow_run` trigger, because `release.yml` creates the GitHub Release with the default
`GITHUB_TOKEN` and GITHUB_TOKEN-raised events (including `release: published`) do not start further
workflows. It uploads a signed `USER_MANAGED` deployment; complete that deployment in the Central
Portal after reviewing it. If the automatic run is ever missed, `publish.yml` can still be started
by hand through its `workflow_dispatch` with the tag. Local preparation, tests and archive creation
do not publish artifacts. Never replace a previously released artifact with different bytes under
the same version.

After the deployment is released on Central, confirm the artifacts are actually resolvable with
`python3 scripts/verify-published-artifacts.py` (optionally `--version <tag>`). It resolves the
published coordinates — including `obfaryn-transformer`, which a consumer such as Obfaryn-Pro
depends on — from Maven Central and loads them, so a release whose artifacts are missing or not yet
propagated is caught before a downstream build fails on it.
