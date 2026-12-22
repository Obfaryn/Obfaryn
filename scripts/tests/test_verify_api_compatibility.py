import importlib.util
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "verify-api-compatibility.py"
spec = importlib.util.spec_from_file_location("verify_api_compatibility", SCRIPT)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class VersionKeyTest(unittest.TestCase):
  def test_numeric_ordering(self):
    self.assertLess(module.version_key("1.7.2"), module.version_key("1.7.3"))
    self.assertLess(module.version_key("1.9.0"), module.version_key("1.10.0"))

  def test_prerelease_below_its_release(self):
    self.assertLess(module.version_key("1.1.0-RC1"), module.version_key("1.1.0"))
    self.assertLess(module.version_key("1.1.0-RC1"), module.version_key("1.1.0-RC2"))


class BaselineSelectionTest(unittest.TestCase):
  """The baseline must be the newest release strictly older than the working tree, so that running
  on the release commit (where the tag being released is already the newest tag, but its artifacts
  are not yet on Maven Central) compares against the previous release, not against itself."""

  def _select(self, current, tags, yanked=()):
    original_run = module.run
    original_version = module.working_tree_version
    original_yanked = module.yanked_versions
    module.run = lambda args, cwd=None: "\n".join(tags) + "\n"
    module.working_tree_version = lambda: current
    module.yanked_versions = lambda: set(yanked)
    try:
      return module.latest_tag_version()
    finally:
      module.run = original_run
      module.working_tree_version = original_version
      module.yanked_versions = original_yanked

  def test_excludes_the_version_being_released(self):
    # v1.7.3 tag already exists on the release commit; baseline must be the prior release.
    self.assertEqual(self._select("1.7.3", ["v1.7.3", "v1.7.2", "v1.7.1"]), "1.7.2")

  def test_works_before_the_tag_exists(self):
    self.assertEqual(self._select("1.7.3", ["v1.7.2", "v1.7.1"]), "1.7.2")

  def test_ignores_a_stray_newer_tag(self):
    self.assertEqual(self._select("1.7.3", ["v1.8.0-RC1", "v1.7.3", "v1.7.2"]), "1.7.2")

  def test_raises_when_no_older_tag(self):
    with self.assertRaises(SystemExit):
      self._select("1.0.0", ["v1.0.0"])

  def test_skips_a_yanked_release(self):
    # 1.14.0 was binary-incompatible and is superseded by 1.14.1; the baseline for 1.14.1 must be
    # the last good release (1.13.0), not the yanked one, so an intended reversion is not flagged.
    self.assertEqual(
      self._select("1.14.1", ["v1.14.1", "v1.14.0", "v1.13.0"], yanked={"1.14.0"}), "1.13.0")

  def test_raises_when_every_older_release_is_yanked(self):
    with self.assertRaises(SystemExit):
      self._select("1.14.1", ["v1.14.1", "v1.14.0"], yanked={"1.14.0"})


class YankedVersionsTest(unittest.TestCase):
  def _read(self, text):
    original_root = module.ROOT
    with tempfile.TemporaryDirectory() as tmp:
      scripts = Path(tmp) / "scripts"
      scripts.mkdir()
      (scripts / "yanked-releases.txt").write_text(text, encoding="utf-8")
      module.ROOT = Path(tmp)
      try:
        return module.yanked_versions()
      finally:
        module.ROOT = original_root

  def test_parses_entries_ignoring_comments_and_v_prefix(self):
    self.assertEqual(
      self._read("# a comment\n1.14.0\nv1.2.3  # inline comment\n\n  # spaced\n"),
      {"1.14.0", "1.2.3"})

  def test_missing_file_is_empty(self):
    original_root = module.ROOT
    with tempfile.TemporaryDirectory() as tmp:
      module.ROOT = Path(tmp)  # no scripts/yanked-releases.txt here
      try:
        self.assertEqual(module.yanked_versions(), set())
      finally:
        module.ROOT = original_root

  def test_repo_file_marks_1_14_0_yanked(self):
    # The committed policy: 1.14.0 is not a valid api-compatibility baseline.
    self.assertIn("1.14.0", module.yanked_versions())


if __name__ == "__main__":
  unittest.main()
