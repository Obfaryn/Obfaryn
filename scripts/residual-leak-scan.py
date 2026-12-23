#!/usr/bin/env python3
"""Residual-leak scan: which *original* identifiers and literals survive verbatim in an output JAR.

Unlike `analyze-recoverable-structure.py` (which builds one fully-known fixture and inspects it),
this is a reusable tool that runs over an *arbitrary* original/obfuscated JAR pair and reports what
of the original program is still present, unchanged, in the obfuscated output's own class files:

  * Renamed-but-leaked names -- for every entry the obfuscator's own `--mapping` says it renamed
    (original simple name != new name), whether that original simple name still appears verbatim as
    a token in the obfuscated class files, and *how* it appears. A name that reappears as a genuine
    reference -- a call or field access the renamer did not rewrite, a kept signature still spelling
    it out, a name embedded in Kotlin `@Metadata` -- is a leak. A name that reappears *only* as an
    annotation element value (e.g. `@SerializedName("roles")`, whose `"roles"` must stay verbatim for
    the framework even though it coincides with a renamed field's original name) is reported
    separately as an advisory "preserved annotation value", not counted as a reference leak: it is a
    necessarily-kept string, not an un-rewritten reference. javap renders annotation element values
    inside double quotes and references unquoted, which is the discriminator; `kotlin.Metadata` is the
    one annotation whose string values are themselves the program's names, so a name surviving only
    there stays a genuine leak.
  * Surviving string literals -- every `CONSTANT_String` value that is present in the original JAR
    and still present verbatim in the obfuscated JAR. With string encryption enabled these should be
    gone; survivors are strings the encoder did not cover.
  * Surviving integer literals -- every `CONSTANT_Integer` constant-pool value present in both. This
    section is advisory: many integers are legitimately kept (array sizes, opcode-level small ints
    never enter the constant pool at all), so a non-zero count is not by itself a defect.

What this is NOT: it is not a decompiler, and "present verbatim in the output" is a deliberately
narrow, checkable claim read straight from the JDK's own `javap` -- not a judgement about whether a
decompiler could reconstruct anything. A name the mapping did not rename, and a string the caller
chose to keep, are correctly *not* reported as leaks (that is what `--mapping` is for); without a
mapping the name section is skipped rather than guessed, because substring-matching arbitrary names
against the whole JAR produces noise, not evidence.

Needs the JDK (`javap`) on PATH. `--self-test` builds its own tiny fixtures with `javac` only (no
Gradle, no obfuscator) and checks that the scanner reports a clean pair as clean and a leaky pair as
leaky; it is wired into CI the same way as `report-summary.py --self-test`.
"""
import argparse
import json
import re
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path


def run(args, check=True):
  result = subprocess.run(list(map(str, args)), text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
  if check and result.returncode:
    raise RuntimeError(f"Command failed ({result.returncode}): {' '.join(map(str, args))}\n{result.stdout[-6000:]}")
  return result.stdout


def extract(jar: Path, into: Path):
  with zipfile.ZipFile(jar) as zf:
    zf.extractall(into)
  return sorted(into.rglob('*.class'))


def javap_verbose(classfile: Path) -> str:
  # -p private members, -c disassembly, -v constant pool. check=False: javap can print and still
  # return non-zero on unusual class files, and a best-effort read is what this tool wants.
  return run(['javap', '-p', '-c', '-v', str(classfile)], check=False)


# A real string literal is a CONSTANT_String entry ("#n = String  #m // the text"), not just any
# Utf8 (which also holds every class name, descriptor and attribute name). Matching String entries
# keeps the string section to actual literals.
_STRING_ENTRY = re.compile(r'^\s*#\d+\s*=\s*String\s+#\d+\s*//\s*(.*)$')
_INT_ENTRY = re.compile(r'^\s*#\d+\s*=\s*Integer\s+(-?\d+)\b')


def constant_literals(class_files):
  """(string-literal values, integer-literal values) across every class file's constant pool."""
  strings, ints = set(), set()
  for classfile in class_files:
    for line in javap_verbose(classfile).splitlines():
      m = _STRING_ENTRY.match(line)
      if m:
        strings.add(m.group(1))
      m = _INT_ENTRY.match(line)
      if m:
        ints.add(int(m.group(1)))
  return strings, ints


# javap prefixes each class with its own metadata: the on-disk (temp) path, size/timestamp, a
# checksum and the source-file note. Those are not class content and their temp paths / checksums
# can coincidentally contain an original name token, so drop them before the name-token search.
_JAVAP_HEADER = re.compile(
    r'^\s*(Classfile\s|Last modified .*; size \d+ bytes$|(?:SHA-\d+|MD5) checksum |Compiled from ")')


def _strip_javap_header(disassembly: str) -> str:
  return '\n'.join(line for line in disassembly.splitlines() if not _JAVAP_HEADER.match(line))


# A leaked token appears in the obfuscated disassembly either as a genuine *reference* (a class /
# field / method name or descriptor the renamer did not rewrite) or only as an annotation *element
# value* -- a string an annotation deliberately carries, like `@SerializedName("roles")`, which must
# stay verbatim for the framework even though it coincides with a renamed field's original name.
# javap renders annotation element values inside double quotes and references unquoted, so the quote
# is the discriminator. `kotlin.Metadata` is the one annotation whose string values ARE the program's
# own names (the Kotlin reflection payload), so a name surviving only there stays a genuine leak.
_UTF8_DECL = re.compile(r'^\s*#\d+\s*=\s*Utf8\b')
_ANNO_OPEN = re.compile(r'^(\s*)([A-Za-z_][\w.$]*)\($')
_ANNO_CLOSE = re.compile(r'^(\s*)\)$')
_QUOTED_SEGMENT = re.compile(r'"[^"]*"')
_METADATA_ANNOTATIONS = frozenset({'kotlin.Metadata'})

# java.lang.Object's overridable methods. An application method with one of these names is (or
# overrides) an Object method, so the renamer keeps the name by necessity and it survives verbatim.
# --ignore-jvm-object-method-names drops them from the renamed-name leak scan so that necessary
# survival is not reported as a leak. OFF by default: such a name can also be an application's own
# unrelated method the renamer genuinely failed to rewrite, and excluding it unconditionally would
# hide that real leak -- so the caller opts in only when the Object-override noise is unwanted.
_JVM_OBJECT_METHOD_NAMES = frozenset({'equals', 'hashCode', 'toString', 'clone', 'finalize'})


def classify_leaked_names(class_files, candidates):
  """Split renamed-name candidates into genuine reference leaks vs preserved annotation values.

  Returns (references, annotation_values). `references` are originals that still appear as a real
  program reference somewhere in the obfuscated classes -- the genuine-leak signal. `annotation_values`
  are originals that appear *only* as a non-`kotlin.Metadata` annotation element value: advisory, a
  necessarily-kept framework string that happens to equal a renamed name. A name appearing both ways
  is a reference (the stronger signal wins). javap's own per-class header lines (temp path, size,
  checksum, "Compiled from") are stripped first so a temp directory or checksum cannot masquerade as
  a leaked name.
  """
  token_patterns = {c: re.compile(rf'(?<![\w$]){re.escape(c)}(?![\w$])') for c in candidates}
  references, annotation_values = set(), set()
  for classfile in class_files:
    stack = []  # (indent, annotation_fqn) for the enclosing pretty-printed annotation blocks
    for raw in _strip_javap_header(javap_verbose(classfile)).splitlines():
      line = raw.rstrip()
      enclosing = stack[-1][1] if stack else None
      is_utf8_decl = bool(_UTF8_DECL.match(line))
      quoted = ' '.join(_QUOTED_SEGMENT.findall(line))
      unquoted = _QUOTED_SEGMENT.sub('', line)
      for name, pattern in token_patterns.items():
        if name in references or not pattern.search(line):
          continue
        # An unquoted occurrence outside a bare Utf8 backing line is a real reference. A quoted
        # occurrence is an annotation element value -- advisory, unless it is in kotlin.Metadata.
        if pattern.search(unquoted) and not is_utf8_decl:
          references.add(name)
        elif quoted and pattern.search(quoted):
          if enclosing in _METADATA_ANNOTATIONS:
            references.add(name)
          else:
            annotation_values.add(name)
      opened = _ANNO_OPEN.match(line)
      closed = _ANNO_CLOSE.match(line)
      if opened:
        stack.append((len(opened.group(1)), opened.group(2)))
      elif closed:
        indent = len(closed.group(1))
        while stack and stack[-1][0] >= indent:
          stack.pop()
  annotation_values -= references
  return references, annotation_values


def read_mapping(path: Path):
  """Original-identity -> new-name entries from the CLI `--mapping` file (` -> ` separated)."""
  entries = {}
  if not path or not path.is_file():
    return entries
  for line in path.read_text().splitlines():
    if ' -> ' not in line:
      continue
    old, new = line.split(' -> ', 1)
    entries[old.strip()] = new.strip()
  return entries


def original_simple_name(key: str) -> str:
  """The simple (unqualified) original name from a mapping key.

  Class keys are internal names with no `.` (`pkg/Outer$Inner`) -> the last `/` segment. Member keys
  are `owner.name(descriptor)` for a method or `owner.name:descriptor` for a field (the owner itself
  uses `/`, never `.`) -> the name is the member part up to the first `(` (method) or `:` (field), so
  a type descriptor like `Ljava/util/.../AtomicReferenceArray;` is never mistaken for the name.
  """
  if '.' not in key:
    return key.split('/')[-1]
  member = key.split('.', 1)[1]
  return re.split(r'[(:]', member, maxsplit=1)[0]


def renamed_pairs(mapping, min_length: int):
  """(original_simple_name, new_name) for entries the obfuscator actually renamed.

  Skips entries whose simple name is unchanged (kept) and names shorter than `min_length` (short or
  common tokens like `a`/`run` match everywhere and would be noise, not evidence).
  """
  pairs = []
  for key, new in mapping.items():
    original = original_simple_name(key)
    new_simple = original_simple_name(new) if ('/' in new or '.' in new) else new
    if original == new_simple or len(original) < min_length:
      continue
    pairs.append((original, new_simple))
  # De-duplicate while preserving order; the same simple name can be renamed in several entries.
  seen = set()
  unique = []
  for original, new in pairs:
    if original in seen:
      continue
    seen.add(original)
    unique.append((original, new))
  return unique


def scan_sets(original_jar: Path, obfuscated_jar: Path, mapping_path: Path, min_name_length: int,
              ignore_jvm_object_methods: bool = False):
  """Raw leak sets for one artifact, before any truncation.

  Returns the full sets the summary and the cross-artifact classification both need:
  `leakedNames` (renamed originals still present verbatim), `renamedChecked` (how many renamed
  names were examined), `survivingStrings`/`survivingInts` and the original literal counts.
  `mappingProvided` is False when no mapping was supplied, so name-leak detection was skipped.
  When `ignore_jvm_object_methods` is set, java.lang.Object's overridable method names are dropped
  from the candidate set (neither checked nor reported) -- see `_JVM_OBJECT_METHOD_NAMES`.
  """
  with tempfile.TemporaryDirectory() as tmp:
    tmp = Path(tmp)
    original_classes = extract(original_jar, tmp / 'original')
    obfuscated_classes = extract(obfuscated_jar, tmp / 'obfuscated')

    original_strings, original_ints = constant_literals(original_classes)
    obfuscated_strings, obfuscated_ints = constant_literals(obfuscated_classes)

    mapping = read_mapping(mapping_path)
    if mapping:
      pairs = renamed_pairs(mapping, min_name_length)
      candidates = {original for original, _ in pairs}
      if ignore_jvm_object_methods:
        candidates -= _JVM_OBJECT_METHOD_NAMES
      leaked_names, annotation_value_names = classify_leaked_names(obfuscated_classes, candidates)
      renamed_checked = candidates
    else:
      leaked_names, annotation_value_names, renamed_checked = set(), set(), set()

    return {
      'mappingProvided': bool(mapping),
      'leakedNames': leaked_names,
      'annotationValueNames': annotation_value_names,
      'renamedChecked': renamed_checked,
      'survivingStrings': original_strings & obfuscated_strings,
      'survivingInts': original_ints & obfuscated_ints,
      'originalStringCount': len(original_strings),
      'originalIntCount': len(original_ints),
    }


def scan(original_jar: Path, obfuscated_jar: Path, mapping_path: Path, min_name_length: int, top: int,
         ignore_jvm_object_methods: bool = False):
  sets = scan_sets(original_jar, obfuscated_jar, mapping_path, min_name_length, ignore_jvm_object_methods)
  surviving_strings = sorted(sets['survivingStrings'])
  surviving_ints = sorted(sets['survivingInts'])

  if sets['mappingProvided']:
    leaked = sorted(sets['leakedNames'])
    annotation_values = sorted(sets['annotationValueNames'])
    name_section = {
      'mappingProvided': True,
      'renamedChecked': len(sets['renamedChecked']),
      'leakedVerbatim': leaked[:top],
      'leakedCount': len(leaked),
      'annotationValues': annotation_values[:top],
      'annotationValueCount': len(annotation_values),
    }
  else:
    name_section = {
      'mappingProvided': False,
      'note': 'No --mapping supplied; renamed-name leak detection skipped (see tool help).',
    }

  return {
    'originalJar': str(original_jar),
    'obfuscatedJar': str(obfuscated_jar),
    'names': name_section,
    'strings': {
      'originalCount': sets['originalStringCount'],
      'survivingVerbatim': surviving_strings[:top],
      'survivingCount': len(surviving_strings),
    },
    'integers': {
      'originalCount': sets['originalIntCount'],
      'survivingVerbatim': surviving_ints[:top],
      'survivingCount': len(surviving_ints),
      'note': 'Advisory: many integers are legitimately kept; a non-zero count is not a defect.',
    },
  }


def read_manifest(path: Path):
  """A release set's artifacts, from a JSON array or a `{"artifacts": [...]}` object.

  Each entry is `{"name"?, "original", "obfuscated", "mapping"?}`; paths resolve relative to the
  manifest's own directory so a set file is portable. A missing `name` defaults to the obfuscated
  file's stem. Validated eagerly so a typo fails before any (slow) javap work begins.
  """
  data = json.loads(path.read_text())
  entries = data['artifacts'] if isinstance(data, dict) else data
  if not isinstance(entries, list) or not entries:
    raise ValueError(f'{path}: expected a non-empty JSON array of artifacts (or {{"artifacts": [...]}})')
  base = path.parent
  artifacts = []
  seen_names = set()
  for index, entry in enumerate(entries):
    if not isinstance(entry, dict) or 'original' not in entry or 'obfuscated' not in entry:
      raise ValueError(f'{path}: artifact #{index} needs at least "original" and "obfuscated"')
    original = (base / entry['original']).resolve()
    obfuscated = (base / entry['obfuscated']).resolve()
    mapping = (base / entry['mapping']).resolve() if entry.get('mapping') else None
    name = entry.get('name') or obfuscated.stem
    if name in seen_names:
      raise ValueError(f'{path}: duplicate artifact name {name!r}')
    seen_names.add(name)
    for jar in (original, obfuscated):
      if not jar.is_file():
        raise ValueError(f'{path}: artifact {name!r}: not a file: {jar}')
    if mapping is not None and not mapping.is_file():
      raise ValueError(f'{path}: artifact {name!r}: not a file: {mapping}')
    artifacts.append({'name': name, 'original': original, 'obfuscated': obfuscated, 'mapping': mapping})
  return artifacts


def classify_cross_artifact(per_artifact):
  """Split leaks shared across a release set into intended-keep vs genuine per-artifact bug.

  A renamed original name that leaks in **every** artifact that renamed it is `uniform`: the
  renamer treated it consistently, so it reads as a deliberately kept/shared reference (an exported
  API, a name pinned by a service file or `@Metadata`) rather than a bug. A name that the renamer
  rewrote cleanly in some artifacts but left behind in others is `partial`: an inconsistency that is
  a real leak in the artifacts where it survived. Surviving strings are split the same way, over the
  artifacts whose original JAR contained the string.
  """
  renamed_in, name_leaked_in = {}, {}
  had_string, string_survived_in = {}, {}
  annotation_value_in = {}
  for art in per_artifact:
    name = art['name']
    sets = art['sets']
    for original in sets['renamedChecked']:
      renamed_in.setdefault(original, set()).add(name)
    for original in sets['leakedNames']:
      name_leaked_in.setdefault(original, set()).add(name)
    for original in sets.get('annotationValueNames', set()):
      annotation_value_in.setdefault(original, set()).add(name)
    # Reconstruct which originals this artifact *could* leak (present in its own original JAR):
    # survivingStrings is already (original & obfuscated), so presence in the original is implied.
    for value in sets['survivingStrings']:
      string_survived_in.setdefault(value, set()).add(name)
      had_string.setdefault(value, set()).add(name)

  def split(leaked_in, population):
    uniform, partial = [], []
    for key, leaked_names in sorted(leaked_in.items()):
      checked = population.get(key, set())
      clean = sorted(checked - leaked_names)
      row = {'value': key, 'leakedIn': sorted(leaked_names)}
      if clean:
        row['cleanIn'] = clean
        partial.append(row)
      else:
        uniform.append(row)
    return uniform, partial

  name_uniform, name_partial = split(name_leaked_in, renamed_in)
  # Strings have no cross-artifact "rename" population; a string is partial only when it survived in
  # some artifacts that contained it and was absent from others' outputs despite being in theirs.
  string_uniform, string_partial = split(string_survived_in, had_string)
  annotation_values = [{'value': key, 'inArtifacts': sorted(arts)}
                       for key, arts in sorted(annotation_value_in.items())]
  return {
    'names': {
      'uniform': name_uniform, 'uniformCount': len(name_uniform),
      'partial': name_partial, 'partialCount': len(name_partial),
      'annotationValues': annotation_values, 'annotationValueCount': len(annotation_values),
      'note': 'uniform = leaked in every artifact that renamed it (likely an intended keep); '
              'partial = rewritten in some artifacts but leaked in others (a genuine leak); '
              'annotationValues = survived only as an annotation element value (advisory, not a '
              'reference leak).',
    },
    'strings': {
      'partial': string_partial, 'partialCount': len(string_partial),
      'uniformCount': len(string_uniform),
    },
  }


def scan_release_set(artifacts, min_name_length: int, top: int, ignore_jvm_object_methods: bool = False):
  per_artifact = []
  for art in artifacts:
    sets = scan_sets(art['original'], art['obfuscated'], art['mapping'], min_name_length, ignore_jvm_object_methods)
    summary = scan(art['original'], art['obfuscated'], art['mapping'], min_name_length, top, ignore_jvm_object_methods)
    per_artifact.append({'name': art['name'], 'sets': sets, 'summary': summary})
  cross = classify_cross_artifact(per_artifact)
  return {
    'mode': 'release-set',
    'artifacts': [{'name': a['name'], **a['summary']} for a in per_artifact],
    'crossArtifact': cross,
  }


def render_release_set_text(result) -> str:
  lines = ['Residual-leak scan (release set)', f"  artifacts: {len(result['artifacts'])}"]
  for art in result['artifacts']:
    names = art['names']
    leaked = names.get('leakedCount', 0) if names['mappingProvided'] else '-'
    lines.append(f"  - {art['name']}: names leaked={leaked}, strings surviving={art['strings']['survivingCount']}")
  cross = result['crossArtifact']['names']
  lines.append(f"  cross-artifact name leaks: {cross['partialCount']} partial (bug), "
               f"{cross['uniformCount']} uniform (likely intended keep)")
  for row in cross['partial']:
    lines.append(f"    PARTIAL {row['value']}: leaked in {row['leakedIn']}, clean in {row['cleanIn']}")
  for row in cross['uniform']:
    lines.append(f"    uniform {row['value']}: leaked in {row['leakedIn']}")
  if cross.get('annotationValueCount'):
    lines.append(f"  preserved annotation values (advisory, not reference leaks): {cross['annotationValueCount']}")
    for row in cross['annotationValues']:
      lines.append(f"    advisory {row['value']}: value in {row['inArtifacts']}")
  strings = result['crossArtifact']['strings']
  lines.append(f"  cross-artifact string survivors: {strings['partialCount']} partial, {strings['uniformCount']} uniform")
  return '\n'.join(lines)


def render_text(result) -> str:
  lines = []
  lines.append('Residual-leak scan')
  lines.append(f"  original:   {result['originalJar']}")
  lines.append(f"  obfuscated: {result['obfuscatedJar']}")
  names = result['names']
  if names['mappingProvided']:
    lines.append(f"  renamed names leaked verbatim: {names['leakedCount']} of {names['renamedChecked']} checked")
    for name in names['leakedVerbatim']:
      lines.append(f"    - {name}")
    if names['leakedCount'] > len(names['leakedVerbatim']):
      lines.append(f"    ... (+{names['leakedCount'] - len(names['leakedVerbatim'])} more)")
    if names.get('annotationValueCount'):
      lines.append(f"  renamed names kept only as annotation values (advisory, not a reference leak):"
                   f" {names['annotationValueCount']}")
      for name in names['annotationValues']:
        lines.append(f"    - {name}")
      if names['annotationValueCount'] > len(names['annotationValues']):
        lines.append(f"    ... (+{names['annotationValueCount'] - len(names['annotationValues'])} more)")
  else:
    lines.append(f"  renamed names: {names['note']}")
  strings = result['strings']
  lines.append(f"  string literals surviving verbatim: {strings['survivingCount']} of {strings['originalCount']} original")
  for value in strings['survivingVerbatim']:
    lines.append(f"    - {value!r}")
  if strings['survivingCount'] > len(strings['survivingVerbatim']):
    lines.append(f"    ... (+{strings['survivingCount'] - len(strings['survivingVerbatim'])} more)")
  integers = result['integers']
  lines.append(f"  integer literals surviving verbatim: {integers['survivingCount']} of {integers['originalCount']} original (advisory)")
  return '\n'.join(lines)


def _compile_jar(work: Path, name: str, package: str, classname: str, sources: dict) -> Path:
  src_dir = work / f'{name}-src'
  classes = work / f'{name}-classes'
  for rel, text in sources.items():
    path = src_dir / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
  classes.mkdir(parents=True, exist_ok=True)
  run(['javac', '-d', str(classes)] + [str(src_dir / rel) for rel in sources])
  jar = work / f'{name}.jar'
  with zipfile.ZipFile(jar, 'w', zipfile.ZIP_DEFLATED) as zf:
    for file in sorted(classes.rglob('*.class')):
      zf.write(file, file.relative_to(classes))
  return jar


def self_test() -> int:
  """Hermetic: javac only, no Gradle and no obfuscator. Validates the *scanner's* detection logic.

  Builds an "original" with a distinctive class/method name, string and int literal, then checks that
  a hand-built clean output (names changed, literals gone) is reported clean and that a non-obfuscated
  output (the original reused as its own "obfuscated" JAR) is reported as leaking all three.
  """
  # Distinctive marker literal standing in for an application string literal the scanner must catch
  # surviving verbatim. Deliberately free of credential-like wording: it is fixture data written to a
  # throwaway temp-dir JAR source for a hermetic self-test, never real secret storage.
  sentinel_string = 'VERBATIM-MARKER-STRING-7'
  magic_int = 90909091
  with tempfile.TemporaryDirectory() as tmp:
    work = Path(tmp)
    original = _compile_jar(work, 'original', 'app', 'LicenseGuard', {
      'app/LicenseGuard.java': (
        'package app;\n'
        'public final class LicenseGuard {\n'
        '  private LicenseGuard() {}\n'
        f'  public static String validateLicenseToken() {{ return "{sentinel_string}"; }}\n'
        f'  public static int magicConstant() {{ return {magic_int}; }}\n'
        '}\n'
      ),
    })
    # Clean output: different class/method names, no secret string, no magic int.
    clean = _compile_jar(work, 'clean', 'a', 'b', {
      'a/b.java': (
        'package a;\n'
        'public final class b {\n'
        '  private b() {}\n'
        '  public static String c() { return "x"; }\n'
        '  public static int d() { return 1; }\n'
        '}\n'
      ),
    })
    mapping = work / 'mapping.txt'
    mapping.write_text(
      'app/LicenseGuard -> a/b\n'
      '  app/LicenseGuard.validateLicenseToken()Ljava/lang/String; -> c\n'
      '  app/LicenseGuard.magicConstant()I -> d\n'
    )

    clean_result = scan(original, clean, mapping, min_name_length=4, top=20)
    assert clean_result['names']['leakedCount'] == 0, clean_result['names']
    assert clean_result['strings']['survivingCount'] == 0, clean_result['strings']
    assert sentinel_string not in clean_result['strings']['survivingVerbatim']

    # Leaky output: the original reused unchanged -- every name and literal must be detected.
    leaky_result = scan(original, original, mapping, min_name_length=4, top=20)
    assert 'LicenseGuard' in leaky_result['names']['leakedVerbatim'], leaky_result['names']
    assert 'validateLicenseToken' in leaky_result['names']['leakedVerbatim'], leaky_result['names']
    assert sentinel_string in leaky_result['strings']['survivingVerbatim'], leaky_result['strings']
    assert magic_int in leaky_result['integers']['survivingVerbatim'], leaky_result['integers']

    # Without a mapping the name section is skipped, not guessed.
    no_mapping = scan(original, original, None, min_name_length=4, top=20)
    assert no_mapping['names']['mappingProvided'] is False

    _annotation_value_self_test(work)
    _release_set_self_test(work)

  print('self-test OK')
  return 0


def _annotation_value_self_test(work: Path):
  """A renamed name surviving only as an annotation element value is advisory, not a reference leak.

  Models the real `@SerializedName("roles")` case: the field is renamed, but a framework annotation
  keeps a string value that coincides with the field's original name. The scanner must report that
  name under `annotationValues` (advisory) and NOT under `leakedVerbatim`, and must not drop it.
  """
  kept = 'roleName'  # length >= min_name_length; distinct enough to rule out incidental matches
  keep_annotation = {
    'anno/Keep.java': (
      'package anno;\n'
      'import java.lang.annotation.*;\n'
      '@Retention(RetentionPolicy.RUNTIME)\n'
      '@Target(ElementType.FIELD)\n'
      'public @interface Keep { String value(); }\n'
    ),
  }
  original = _compile_jar(work, 'av-original', 'app', 'Bean', {
    **keep_annotation,
    'app/Bean.java': (
      'package app;\n'
      'import anno.Keep;\n'
      'public final class Bean {\n'
      f'  @Keep("{kept}") public int {kept};\n'
      '}\n'
    ),
  })
  # Output: the field is renamed to `c`, but the annotation keeps the original name as its value.
  renamed = _compile_jar(work, 'av-renamed', 'app', 'Bean', {
    **keep_annotation,
    'app/Bean.java': (
      'package app;\n'
      'import anno.Keep;\n'
      'public final class Bean {\n'
      f'  @Keep("{kept}") public int c;\n'
      '}\n'
    ),
  })
  mapping = work / 'av-map.txt'
  mapping.write_text(f'app/Bean.{kept}:I -> c\n')

  result = scan(original, renamed, mapping, min_name_length=4, top=20)
  names = result['names']
  assert kept not in names['leakedVerbatim'], names
  assert names['leakedCount'] == 0, names
  assert kept in names['annotationValues'], names
  assert names['annotationValueCount'] == 1, names

  # A name that genuinely survives as a reference (original reused unchanged) stays a reference leak,
  # not an advisory annotation value -- the reclassification must not swallow real leaks.
  leaky = scan(original, original, mapping, min_name_length=4, top=20)
  assert kept in leaky['names']['leakedVerbatim'], leaky['names']
  assert kept not in leaky['names']['annotationValues'], leaky['names']


def _release_set_self_test(work: Path):
  """Two artifacts share two renamed names; one leaks in both (uniform), one in only one (partial).

  `keptRef` is renamed in both artifacts yet appears verbatim in both outputs, so it classifies as a
  uniform leak (a consistently kept/shared reference, not a per-artifact bug). `partialRef` is
  renamed in both but leaks only in the second artifact, so it is a partial leak: the renamer missed
  it in one artifact while rewriting it cleanly in the other.
  """
  shared = _compile_jar(work, 'rs-original', 'app', 'Model', {
    'app/Model.java': (
      'package app;\n'
      'public final class Model {\n'
      '  private Model() {}\n'
      '  public static String keptRef() { return "k"; }\n'
      '  public static String partialRef() { return "p"; }\n'
      '}\n'
    ),
  })
  # Artifact 1 output: renamed away, but deliberately re-mentions the token keptRef (a kept
  # reference) while leaving no partialRef token at all.
  a1 = _compile_jar(work, 'rs-a1', 'a', 'X', {
    'a/X.java': (
      'package a;\n'
      'public final class X {\n'
      '  private X() {}\n'
      '  public static String a() { return "keptRef"; }\n'
      '  public static String c() { return "ok"; }\n'
      '}\n'
    ),
  })
  map1 = work / 'rs-map1.txt'
  map1.write_text(
    'app/Model -> a/X\n'
    '  app/Model.keptRef()Ljava/lang/String; -> a\n'
    '  app/Model.partialRef()Ljava/lang/String; -> c\n'
  )
  # Artifact 2 output: the original reused unchanged, so both renamed names leak verbatim.
  map2 = work / 'rs-map2.txt'
  map2.write_text(
    'app/Model -> a2/Y\n'
    '  app/Model.keptRef()Ljava/lang/String; -> q\n'
    '  app/Model.partialRef()Ljava/lang/String; -> r\n'
  )

  manifest = work / 'rs-manifest.json'
  manifest.write_text(json.dumps({'artifacts': [
    {'name': 'one', 'original': shared.name, 'obfuscated': a1.name, 'mapping': map1.name},
    {'name': 'two', 'original': shared.name, 'obfuscated': shared.name, 'mapping': map2.name},
  ]}))

  artifacts = read_manifest(manifest)
  assert [a['name'] for a in artifacts] == ['one', 'two']
  result = scan_release_set(artifacts, min_name_length=4, top=20)

  names = result['crossArtifact']['names']
  uniform = {row['value'] for row in names['uniform']}
  partial = {row['value'] for row in names['partial']}
  assert 'keptRef' in uniform, names
  assert 'partialRef' in partial, names
  # The partial row records exactly where it leaked and where it was clean.
  partial_ref = next(row for row in names['partial'] if row['value'] == 'partialRef')
  assert partial_ref['leakedIn'] == ['two'] and partial_ref['cleanIn'] == ['one'], partial_ref

  # A manifest naming a missing file fails before any scan work.
  bad = work / 'rs-bad.json'
  bad.write_text(json.dumps([{'original': 'nope.jar', 'obfuscated': 'nope.jar'}]))
  try:
    read_manifest(bad)
    raise AssertionError('expected a missing-file error')
  except ValueError:
    pass


def main() -> int:
  parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
  parser.add_argument('--original', type=Path, help='the pre-obfuscation input JAR')
  parser.add_argument('--obfuscated', type=Path, help='the obfuscated output JAR to scan')
  parser.add_argument('--mapping', type=Path, help='the obfuscator --mapping file (enables name-leak detection)')
  parser.add_argument('--release-set', type=Path,
                      help='scan a set of artifacts from a JSON manifest and classify leaks shared across '
                           'them: uniform (in every artifact that renamed the name; likely an intended keep) '
                           'vs partial (rewritten in some, leaked in others; a genuine leak). '
                           'Mutually exclusive with --original/--obfuscated.')
  parser.add_argument('--min-name-length', type=int, default=4, help='skip renamed names shorter than this (default 4)')
  parser.add_argument('--ignore-jvm-object-method-names', action='store_true',
                      help="don't count java.lang.Object's overridable method names (equals, hashCode, "
                           'toString, clone, finalize) as renamed-name leaks -- they survive by '
                           'necessity when an application method overrides Object (default: counted)')
  parser.add_argument('--top', type=int, default=20, help='how many sample leaks to list per section (default 20)')
  parser.add_argument('--json', type=Path, help='write the machine-readable result here')
  parser.add_argument('--fail-on-leak', action='store_true',
                      help='exit non-zero if any name or string leak is found (for CI gating)')
  parser.add_argument('--self-test', action='store_true', help='run built-in detection checks and exit')
  args = parser.parse_args()

  if args.self_test:
    return self_test()

  if args.release_set:
    if args.original or args.obfuscated:
      parser.error('--release-set is mutually exclusive with --original/--obfuscated')
    if not args.release_set.is_file():
      parser.error(f'not a file: {args.release_set}')
    try:
      artifacts = read_manifest(args.release_set)
    except (ValueError, KeyError, json.JSONDecodeError) as error:
      parser.error(str(error))
    result = scan_release_set(artifacts, args.min_name_length, args.top, args.ignore_jvm_object_method_names)
    print(render_release_set_text(result))
    if args.json:
      args.json.write_text(json.dumps(result, indent=2, sort_keys=True))
    if args.fail_on_leak:
      # A partial name leak is the genuine-bug signal; uniform leaks read as intended keeps and do
      # not gate on their own. Any surviving string is still a miss and gates as in single-pair mode.
      if result['crossArtifact']['names']['partialCount'] or \
          any(a['strings']['survivingCount'] for a in result['artifacts']):
        return 1
    return 0

  if not args.original or not args.obfuscated:
    parser.error('--original and --obfuscated are required (or use --release-set or --self-test)')
  for jar in (args.original, args.obfuscated):
    if not jar.is_file():
      parser.error(f'not a file: {jar}')

  result = scan(args.original, args.obfuscated, args.mapping, args.min_name_length, args.top,
                args.ignore_jvm_object_method_names)
  print(render_text(result))
  if args.json:
    args.json.write_text(json.dumps(result, indent=2, sort_keys=True))

  if args.fail_on_leak:
    leaked = result['names'].get('leakedCount', 0) + result['strings']['survivingCount']
    if leaked:
      return 1
  return 0


if __name__ == '__main__':
  sys.exit(main())
