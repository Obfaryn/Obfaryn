import importlib.util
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

  def _select(self, current, tags):
    original_run = module.run
    original_version = module.working_tree_version
    module.run = lambda args, cwd=None: "\n".join(tags) + "\n"
    module.working_tree_version = lambda: current
    try:
      return module.latest_tag_version()
    finally:
      module.run = original_run
      module.working_tree_version = original_version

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


if __name__ == "__main__":
  unittest.main()
