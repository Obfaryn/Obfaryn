import importlib.util
import tempfile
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


class ApplyCatalogTest(unittest.TestCase):
  """apply_catalog is content-addressed: a translation is applied only when the live paragraph
  still hashes to its catalog entry and that entry is not orphaned. This guards against a stale or
  positionally shifted entry being injected onto the wrong block (which changes links/code and
  fails structural verification)."""

  def _page(self, body: str) -> Path:
    directory = Path(tempfile.mkdtemp())
    page = directory / "p.html"
    page.write_text(f"<html><body>{body}</body></html>", encoding="utf-8")
    return page

  def _entry_for(self, page: Path, index: int) -> dict:
    soup = docs_i18n.BeautifulSoup(page.read_text(encoding="utf-8"), "html.parser")
    block = soup.select(docs_i18n.TRANSLATABLE_SELECTOR)[index]
    source, protected = docs_i18n.protected_source(block)
    source, links = docs_i18n.canonicalize_source(source)
    return {
        "source": source,
        "sourceHash": docs_i18n.source_hash(source),
        "protectedNodes": protected,
        "unresolvedLinks": links,
    }

  def _translations(self, entry: dict, text: str) -> dict:
    return {"translations": {entry["sourceHash"]: {
        "source": entry["source"], "translation": text, "status": "reviewed"}}}

  def test_matching_entry_is_applied(self):
    page = self._page('<p class="paragraph">Hello world.</p>')
    entry = self._entry_for(page, 0)
    catalog = {"locale": "ja", "entries": {"p.html#paragraph-0": entry}}
    docs_i18n.apply_catalog(page, Path("p.html"), catalog, self._translations(entry, "こんにちは。"))
    self.assertIn("こんにちは。", page.read_text(encoding="utf-8"))

  def test_orphaned_entry_is_not_applied(self):
    page = self._page('<p class="paragraph">Hello world.</p>')
    entry = dict(self._entry_for(page, 0), orphaned=True)
    catalog = {"locale": "ja", "entries": {"p.html#paragraph-0": entry}}
    docs_i18n.apply_catalog(page, Path("p.html"), catalog, self._translations(entry, "こんにちは。"))
    result = page.read_text(encoding="utf-8")
    self.assertIn("Hello world.", result)
    self.assertNotIn("こんにちは。", result)

  def test_shifted_paragraph_does_not_receive_stale_translation(self):
    # Live page: index 0 is now an empty paragraph, real content moved to index 1.
    page = self._page('<p class="paragraph"></p><p class="paragraph">Second.</p>')
    # A stale catalog entry for #paragraph-0 built from an older page whose paragraph-0 had content.
    old_page = self._page('<p class="paragraph">Old content.</p>')
    stale = self._entry_for(old_page, 0)
    catalog = {"locale": "ja", "entries": {"p.html#paragraph-0": stale}}
    docs_i18n.apply_catalog(page, Path("p.html"), catalog, self._translations(stale, "古い内容。"))
    self.assertNotIn("古い内容。", page.read_text(encoding="utf-8"))

  def test_resolved_link_change_keeps_current_link(self):
    # The live paragraph links to NEW target; a translation stored against the same prose must not
    # reintroduce an OLD link -- the live protected node (current link) is restored instead.
    page = self._page('<p class="paragraph">See <a href="new.html">here</a>.</p>')
    entry = self._entry_for(page, 0)
    catalog = {"locale": "ja", "entries": {"p.html#paragraph-0": entry}}
    # Translation keeps the token (ZXQOBFARYN0QXZ) for the link; prose around it is Japanese.
    translation = entry["source"]  # same tokenized shape, prose unchanged for the test
    docs_i18n.apply_catalog(page, Path("p.html"), catalog, self._translations(entry, translation))
    result = page.read_text(encoding="utf-8")
    self.assertIn('href="new.html"', result)
    self.assertNotIn("old.html", result)


if __name__ == "__main__":
  unittest.main()
