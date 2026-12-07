import importlib.util
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "docs-i18n" / "docs_i18n.py"
spec = importlib.util.spec_from_file_location("docs_i18n", SCRIPT)
docs_i18n = importlib.util.module_from_spec(spec)
spec.loader.exec_module(docs_i18n)


def paragraph(signature: str) -> str:
  return (f'See <span data-unresolved-link="Config//{signature}/">classpath</span> and '
          f'<span data-unresolved-link="Other//{signature}/">more</span>.')


class UnresolvedLinkTest(unittest.TestCase):
  def test_signature_change_keeps_source_hash(self):
    old, old_links = docs_i18n.canonicalize_source(paragraph("#kotlin.Boolean"))
    new, new_links = docs_i18n.canonicalize_source(paragraph("#kotlin.Boolean#kotlin.Boolean"))
    self.assertEqual(old, new)
    self.assertEqual(docs_i18n.source_hash(old), docs_i18n.source_hash(new))
    self.assertNotEqual(old_links, new_links)

  def test_prose_change_changes_source_hash(self):
    a, _ = docs_i18n.canonicalize_source(paragraph("#x"))
    b, _ = docs_i18n.canonicalize_source(paragraph("#x").replace("See", "Read"))
    self.assertNotEqual(docs_i18n.source_hash(a), docs_i18n.source_hash(b))

  def test_restore_uses_current_links_in_order(self):
    _, links = docs_i18n.canonicalize_source(paragraph("#new"))
    translated = 'ja <span data-unresolved-link="@">a</span> <span data-unresolved-link="@">b</span>'
    restored = docs_i18n.restore_unresolved_links(translated, links)
    self.assertEqual(docs_i18n.UNRESOLVED_LINK.findall(restored), links)

  def test_restore_leaves_fragment_when_count_differs(self):
    translated = 'ja <span data-unresolved-link="@">a</span>'
    self.assertEqual(docs_i18n.restore_unresolved_links(translated, ["x", "y"]), translated)


if __name__ == "__main__":
  unittest.main()
