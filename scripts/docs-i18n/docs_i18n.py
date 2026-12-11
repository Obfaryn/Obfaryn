#!/usr/bin/env python3
"""Build localized copies of Dokka HTML without modifying API structure."""

from __future__ import annotations

import argparse
import hashlib
import html
import json
import re
import shutil
import sys
from pathlib import Path

try:
  from bs4 import BeautifulSoup, NavigableString, Tag
except ModuleNotFoundError:
  BeautifulSoup = None
  NavigableString = None
  Tag = object


SCHEMA_VERSION = 2
TRANSLATABLE_SELECTOR = "p.paragraph"
PROTECTED_SELECTOR = "a, code, pre, .symbol"
TOKEN_PATTERN = re.compile(r"ZXQOBFARYN(\d+)QXZ")
# Dokka embeds the full callable signature (e.g. every constructor parameter type) in
# unresolved-link attributes. It is irrelevant prose-wise, but changes whenever the
# signature does, so it is excluded from the source hash and restored when building.
UNRESOLVED_LINK = re.compile(r'data-unresolved-link="([^"]*)"')
UNRESOLVED_LINK_PLACEHOLDER = 'data-unresolved-link="@"'
LANGUAGE_STYLESHEET = Path(__file__).with_name("docs-i18n.css")
HIGH_RISK = re.compile(
    r"\b(must(?:\s+not)?|nullable|non-null|thread-safe|not\s+thread-safe|"
    r"throws?|exception|security|required|forbidden|unless|only\s+if)\b",
    re.IGNORECASE,
)
GENERATED_DOKKA_TEXT = {
    "Returns a representation of an immutable list of all enum entries, in the order they're declared.",
    "This method may be used to iterate over the enum entries.",
    "Returns the enum constant of this type with the specified name. The string must match exactly an identifier used to declare an enum constant in this type. (Extraneous whitespace characters are not permitted.)",
    "Returns an array containing the constants of this enum type, in the order they're declared.",
    "Returns an immutable ZXQOBFARYN0QXZ list containing the constants of this enum type, in the order they're declared.",
    "if this enum type has no constant with the specified name",
    "This method may be used to iterate over the constants.",
    "The function returns a new instance of the array on every call. The array could be mutated, so working with it may also require defensive copying. Consider using ZXQOBFARYN0QXZ property as a more efficient alternative returning an immutable list of enum entries.",
}


def require_html_parser() -> None:
  if BeautifulSoup is None:
    raise RuntimeError(
        "Beautiful Soup is required for HTML processing; install scripts/docs-i18n/requirements.txt"
    )


def read_json(path: Path) -> dict:
  if not path.exists():
    return {"schemaVersion": SCHEMA_VERSION, "locale": path.parent.name, "entries": {}}
  return json.loads(path.read_text(encoding="utf-8"))


def write_json(path: Path, value: dict) -> None:
  path.parent.mkdir(parents=True, exist_ok=True)
  path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def source_hash(source: str) -> str:
  return hashlib.sha256(source.encode("utf-8")).hexdigest()


def canonicalize_source(source: str) -> tuple[str, list[str]]:
  """Replace unresolved-link attribute values with a stable placeholder."""
  links = UNRESOLVED_LINK.findall(source)
  return UNRESOLVED_LINK.sub(UNRESOLVED_LINK_PLACEHOLDER, source), links


def restore_unresolved_links(fragment: str, links: list[str]) -> str:
  """Put the current build's unresolved-link values back, in document order."""
  if len(UNRESOLVED_LINK.findall(fragment)) != len(links):
    return fragment
  values = iter(links)
  return UNRESOLVED_LINK.sub(lambda _: f'data-unresolved-link="{next(values)}"', fragment)


def html_files(root: Path):
  yield from sorted(root.rglob("*.html"))


def protected_source(block: Tag) -> tuple[str, list[str]]:
  clone = BeautifulSoup(str(block), "html.parser").select_one(block.name)
  protected: list[str] = []
  for node in list(clone.select(PROTECTED_SELECTOR)):
    if node.find_parent(PROTECTED_SELECTOR):
      continue
    # Letter-only sentinels behave as unknown proper names in Argos models. In
    # contrast, underscore-heavy placeholders are commonly split or rewritten.
    token = f"ZXQOBFARYN{len(protected)}QXZ"
    protected.append(str(node))
    node.replace_with(NavigableString(token))
  return clone.decode_contents().strip(), protected


def entry_id(relative: Path, index: int) -> str:
  return f"{relative.as_posix()}#paragraph-{index}"


def extract(root: Path) -> dict[str, dict]:
  require_html_parser()
  result: dict[str, dict] = {}
  for page in html_files(root):
    relative = page.relative_to(root)
    soup = BeautifulSoup(page.read_text(encoding="utf-8"), "html.parser")
    for index, block in enumerate(soup.select(TRANSLATABLE_SELECTOR)):
      source, protected = protected_source(block)
      source, links = canonicalize_source(source)
      plain_text = BeautifulSoup(source, "html.parser").get_text(" ", strip=True)
      if not source or not plain_text or plain_text in GENERATED_DOKKA_TEXT:
        continue
      key = entry_id(relative, index)
      result[key] = {
          "source": source,
          "sourceHash": source_hash(source),
          "protectedNodes": protected,
          "unresolvedLinks": links,
          "highRisk": bool(HIGH_RISK.search(plain_text)),
      }
  return result


def sync(args: argparse.Namespace) -> int:
  catalog = read_json(args.catalog)
  entries = catalog.setdefault("entries", {})
  found = extract(args.input)
  for key, current in found.items():
    previous = entries.get(key)
    if previous is None:
      entries[key] = current
      continue
    previous.update(current)
    previous.pop("orphaned", None)
    if not current.get("unresolvedLinks"):
      previous.pop("unresolvedLinks", None)
    previous.pop("translation", None)
    previous.pop("status", None)
    previous.pop("engine", None)
  for key in sorted(set(entries) - set(found)):
    entries[key]["orphaned"] = True
  catalog["schemaVersion"] = SCHEMA_VERSION
  catalog["entries"] = dict(sorted(entries.items()))
  write_json(args.catalog, catalog)
  counts: dict[str, int] = {}
  for value in entries.values():
    counts[value.get("status", "unknown")] = counts.get(value.get("status", "unknown"), 0) + 1
  print(f"Synchronized {len(found)} fragments: {counts}")
  return 0


def normalize(args: argparse.Namespace) -> int:
  """Normalize a generated catalog after importing it from an Actions artifact."""
  catalog = read_json(args.catalog)
  for value in catalog.get("entries", {}).values():
    value.pop("translation", None)
    value.pop("status", None)
    value.pop("engine", None)
  catalog["schemaVersion"] = SCHEMA_VERSION
  write_json(args.catalog, catalog)
  print(f"Normalized {len(catalog.get('entries', {}))} catalog entries")
  return 0


def validate_translations(args: argparse.Namespace) -> int:
  catalog = read_json(args.catalog)
  translations = read_json(args.translations).get("translations", {})
  known_hashes = {value["sourceHash"] for value in catalog.get("entries", {}).values()}
  failures: list[str] = []
  unused: list[str] = []
  for digest, value in translations.items():
    source = value.get("source", "")
    translation = value.get("translation", "")
    if source_hash(source) != digest:
      failures.append(f"source hash mismatch: {digest}")
    if digest not in known_hashes:
      # A translation whose English source changed (e.g. a KDoc edit) is left orphaned until it is
      # re-translated or pruned. The format deliberately RETAINS such entries for review (see the
      # i18n README) and `status` reports them as "stale" without blocking, so this is NOT a
      # validation failure -- treating it as one broke the publish job on every KDoc wording change.
      unused.append(digest)
      continue
    if not translation:
      failures.append(f"empty translation: {digest}")
    if TOKEN_PATTERN.findall(source) != TOKEN_PATTERN.findall(translation):
      failures.append(f"protected-node tokens changed: {digest}")
    if value.get("status") not in {"machine", "reviewed"}:
      failures.append(f"invalid translation status: {digest}")
  if unused:
    print(f"Note: {len(unused)} translation(s) retained but no longer used by the catalog (stale); "
          f"not a failure. Run `status` for the list, or prune them from translations.json.",
          file=sys.stderr)
  if failures:
    print("\n".join(failures), file=sys.stderr)
    return 1
  print(f"Validated {len(translations) - len(unused)} active translations "
        f"({len(unused)} stale, ignored)")
  return 0


def plain_source(source: str) -> str:
  text = re.sub(r"<[^>]+>", "", source)
  return " ".join(html.unescape(text).split())


def translation_status(args: argparse.Namespace) -> int:
  catalog = read_json(args.catalog)
  translations = read_json(args.translations).get("translations", {})
  active_by_hash: dict[str, dict] = {}
  for page, value in catalog.get("entries", {}).items():
    if value.get("orphaned"):
      continue
    digest = value["sourceHash"]
    current = active_by_hash.setdefault(
        digest,
        {
            "source": value.get("source", ""),
            "highRisk": False,
            "pages": [],
        },
    )
    current["highRisk"] = current["highRisk"] or bool(value.get("highRisk"))
    current["pages"].append(page.split("#", 1)[0])

  reviewed: list[str] = []
  machine: list[str] = []
  missing: list[str] = []
  for digest in sorted(active_by_hash):
    status = translations.get(digest, {}).get("status")
    if status == "reviewed":
      reviewed.append(digest)
    elif status == "machine":
      machine.append(digest)
    else:
      missing.append(digest)
  stale = sorted(set(translations) - set(active_by_hash))
  high_risk_missing = [digest for digest in missing if active_by_hash[digest]["highRisk"]]
  total = len(active_by_hash)
  percent = 100.0 if total == 0 else len(reviewed) * 100.0 / total

  lines = [
      f"Translation coverage ({catalog.get('locale', 'unknown')})",
      f"Reviewed: {len(reviewed)}/{total} ({percent:.1f}%)",
      f"Machine: {len(machine)}",
      f"Missing: {len(missing)}",
      f"Stale: {len(stale)}",
      f"High-risk missing: {len(high_risk_missing)}",
  ]
  print("\n".join(lines))
  for digest in missing:
    value = active_by_hash[digest]
    marker = " [HIGH RISK]" if value["highRisk"] else ""
    print(f"- {digest}{marker} {value['pages'][0]}: {plain_source(value['source'])}")

  if args.github_summary:
    summary = [
        f"## {catalog.get('locale', 'unknown')} API translation coverage",
        "",
        "| State | Unique fragments |",
        "| --- | ---: |",
        f"| Reviewed | {len(reviewed)} / {total} ({percent:.1f}%) |",
        f"| Machine, review required | {len(machine)} |",
        f"| Missing, English fallback | {len(missing)} |",
        f"| Stale or unused | {len(stale)} |",
        f"| High-risk missing | {len(high_risk_missing)} |",
        "",
    ]
    if missing:
      summary.extend(["<details>", "<summary>Missing translations</summary>", ""])
      for digest in missing:
        value = active_by_hash[digest]
        marker = " **HIGH RISK**" if value["highRisk"] else ""
        source = plain_source(value["source"]).replace("|", "\\|")
        summary.append(f"- `{digest}`{marker} — {value['pages'][0]} — {source}")
      summary.extend(["", "</details>", ""])
    else:
      summary.extend(["✅ All active documentation fragments have reviewed translations.", ""])
    if stale:
      summary.append(
          f"ℹ️ {len(stale)} translation(s) are retained but no longer used by the current Dokka output."
      )
      summary.append("")
    args.github_summary.parent.mkdir(parents=True, exist_ok=True)
    with args.github_summary.open("a", encoding="utf-8") as output:
      output.write("\n".join(summary))
  return 0


def restore_fragment(translated: str, protected: list[str]) -> str:
  expected = [str(i) for i in range(len(protected))]
  if TOKEN_PATTERN.findall(translated) != expected:
    raise ValueError("translation does not preserve protected-node tokens")
  for index, html in enumerate(protected):
    translated = translated.replace(f"ZXQOBFARYN{index}QXZ", html)
  return translated


def apply_catalog(page: Path, relative: Path, catalog: dict, translations: dict) -> None:
  require_html_parser()
  soup = BeautifulSoup(page.read_text(encoding="utf-8"), "html.parser")
  if soup.html:
    soup.html["lang"] = catalog.get("locale", "ja")
  entries = catalog.get("entries", {})
  table = translations.get("translations", {})
  for index, block in enumerate(soup.select(TRANSLATABLE_SELECTOR)):
    value = entries.get(entry_id(relative, index))
    # An orphaned catalog entry no longer corresponds to live content; never apply it.
    if not value or value.get("orphaned"):
      continue
    # Content-addressed application: re-derive the live fragment and apply a translation only when
    # the page's current content still hashes to the catalog entry. The positional `#paragraph-N`
    # key alone is not enough -- when paragraphs shift (e.g. Dokka emits an empty paragraph, or a
    # cross-reference link re-resolves after an API change), a stale entry would otherwise be
    # injected onto the wrong block, changing its links/code and failing structural verification.
    # Restoring from the LIVE protected nodes and unresolved links (not the catalog's stored copy)
    # guarantees the localized page keeps exactly the current English links, code and symbols.
    live_source, live_protected = protected_source(block)
    live_source, live_links = canonicalize_source(live_source)
    if source_hash(live_source) != value["sourceHash"]:
      continue
    translated = table.get(value["sourceHash"])
    if not translated or translated.get("status") not in {"machine", "reviewed"}:
      continue
    # Restore links before protected nodes: those carry their own untouched attributes.
    text = restore_unresolved_links(translated["translation"], live_links)
    try:
      fragment = restore_fragment(text, live_protected)
    except ValueError:
      # Token/protected-node mismatch: fall back to English rather than emit broken structure.
      continue
    replacement = BeautifulSoup(fragment, "html.parser")
    block.clear()
    for child in list(replacement.contents):
      block.append(child)
    if translated.get("status") == "machine":
      block["data-translation-status"] = "machine"
  page.write_text(str(soup), encoding="utf-8")


def inject_switch(page: Path, relative: Path, localized: bool) -> None:
  require_html_parser()
  soup = BeautifulSoup(page.read_text(encoding="utf-8"), "html.parser")
  controls = soup.select_one(".navigation-controls")
  if controls is None or soup.select_one(".docs-language-switch"):
    return
  depth = len(relative.parts) - 1
  if localized:
    target = "../" * (depth + 1) + relative.as_posix()
    current = "日本語"
  else:
    target = "../" * depth + "ja/" + relative.as_posix()
    current = "English"

  stylesheet = soup.new_tag(
      "link",
      rel="stylesheet",
      href="../" * depth + "styles/docs-i18n.css",
  )
  if soup.head:
    soup.head.append(stylesheet)

  menu = soup.new_tag("details")
  menu["class"] = "docs-language-switch"
  summary = soup.new_tag("summary")
  summary["aria-label"] = f"Language: {current}"
  icon = soup.new_tag("span")
  icon["class"] = "docs-language-icon"
  icon["aria-hidden"] = "true"
  icon.string = "文"
  label = soup.new_tag("span")
  label["class"] = "docs-language-current"
  label.string = current
  summary.extend([icon, label])
  menu.append(summary)

  options = soup.new_tag("nav")
  options["class"] = "docs-language-options"
  options["aria-label"] = "Languages"
  for language in ("English", "日本語"):
    if language == current:
      option = soup.new_tag("span")
      option["aria-current"] = "page"
      option["class"] = "docs-language-option is-active"
    else:
      option = soup.new_tag("a", href=target)
      option["class"] = "docs-language-option"
    option.string = language
    options.append(option)
  menu.append(options)
  controls.insert(0, menu)
  page.write_text(str(soup), encoding="utf-8")


def build(args: argparse.Namespace) -> int:
  if args.output.exists():
    shutil.rmtree(args.output)
  shutil.copytree(args.input, args.output)
  localized = args.output / args.locale
  shutil.copytree(args.input, localized)
  for root in (args.output, localized):
    styles = root / "styles"
    styles.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(LANGUAGE_STYLESHEET, styles / LANGUAGE_STYLESHEET.name)
  catalog = read_json(args.catalog)
  translations = read_json(args.translations)
  for english_page in html_files(args.output):
    if localized in english_page.parents:
      continue
    inject_switch(english_page, english_page.relative_to(args.output), localized=False)
  for page in html_files(localized):
    relative = page.relative_to(localized)
    apply_catalog(page, relative, catalog, translations)
    inject_switch(page, relative, localized=True)
  print(f"Built English and {args.locale} sites at {args.output}")
  return 0


def normalized_structure(path: Path) -> tuple[list[str], list[str], list[str]]:
  require_html_parser()
  soup = BeautifulSoup(path.read_text(encoding="utf-8"), "html.parser")
  links = [
      node.get("href", "")
      for node in soup.select("a[href]")
      if node.find_parent(class_="docs-language-switch") is None
  ]
  symbols = [node.get_text(" ", strip=True) for node in soup.select(".symbol")]
  code = [node.get_text(" ", strip=True) for node in soup.select("code, pre")]
  return links, symbols, code


def verify(args: argparse.Namespace) -> int:
  failures: list[str] = []
  english_pages = list(html_files(args.english))
  for english in english_pages:
    relative = english.relative_to(args.english)
    localized = args.localized / relative
    if not localized.exists():
      failures.append(f"missing localized page: {relative}")
      continue
    if normalized_structure(english) != normalized_structure(localized):
      failures.append(f"API structure changed: {relative}")
  if failures:
    print("\n".join(failures[:50]), file=sys.stderr)
    return 1
  print(f"Verified {len(english_pages)} localized pages; links, symbols, and code are unchanged")
  return 0


def parser() -> argparse.ArgumentParser:
  root = argparse.ArgumentParser()
  commands = root.add_subparsers(dest="command", required=True)
  sync_parser = commands.add_parser("sync")
  sync_parser.add_argument("--input", type=Path, required=True)
  sync_parser.add_argument("--catalog", type=Path, required=True)
  sync_parser.set_defaults(run=sync)
  normalize_parser = commands.add_parser("normalize")
  normalize_parser.add_argument("--catalog", type=Path, required=True)
  normalize_parser.set_defaults(run=normalize)
  validate_parser = commands.add_parser("validate-translations")
  validate_parser.add_argument("--catalog", type=Path, required=True)
  validate_parser.add_argument("--translations", type=Path, required=True)
  validate_parser.set_defaults(run=validate_translations)
  status_parser = commands.add_parser("status")
  status_parser.add_argument("--catalog", type=Path, required=True)
  status_parser.add_argument("--translations", type=Path, required=True)
  status_parser.add_argument("--github-summary", type=Path)
  status_parser.set_defaults(run=translation_status)
  build_parser = commands.add_parser("build")
  build_parser.add_argument("--input", type=Path, required=True)
  build_parser.add_argument("--output", type=Path, required=True)
  build_parser.add_argument("--catalog", type=Path, required=True)
  build_parser.add_argument("--translations", type=Path, required=True)
  build_parser.add_argument("--locale", default="ja")
  build_parser.set_defaults(run=build)
  verify_parser = commands.add_parser("verify")
  verify_parser.add_argument("--english", type=Path, required=True)
  verify_parser.add_argument("--localized", type=Path, required=True)
  verify_parser.set_defaults(run=verify)
  return root


if __name__ == "__main__":
  arguments = parser().parse_args()
  raise SystemExit(arguments.run(arguments))
