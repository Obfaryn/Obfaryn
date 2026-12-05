#!/usr/bin/env python3
"""Gate: verify a protection feature's strength-evaluation record is present and fully filled in.

The independent strength-evaluation framework (docs/strength-evaluation.md) requires every candidate
protection-strength feature to ship with a completed evaluation record -- both the measured cost
axis and the structured recovery-cost axis -- so a feature is justified by evidence, not by looking
complex. This script is the mechanical half of that gate. It does **not** judge whether a feature is
strong or whether its costs are worth it (that is a human reading of the record); it checks only that
the record *exists and every required section is filled in*, so an empty or stub record cannot slip
through as "evaluated".

It reads the record's language-neutral section markers (`<!-- eval:... -->`, kept from the template
in docs/experiments/) rather than heading text, so it works identically on the English and Japanese
records. A section counts as unfilled when it is empty or still contains the `TODO` placeholder the
template seeds. A record whose `claim-strength` is `strong` must additionally carry a filled
`blind-recovery` section (the blind JAR-only manual recovery the framework escalates to for strong
claims); `moderate` and `informational` claims do not require it.

Exit status mirrors `obfaryn abi-diff`: 0 when the record is complete, 1 when it is not (the missing
or unfilled sections are named), so it drops into a pre-merge/CI check by exit code.
"""
import argparse
import json
import re
import sys
from pathlib import Path

MARKER = re.compile(r'<!--\s*eval:([a-z0-9-]+)\s*-->')
PLACEHOLDER = 'TODO'
REQUIRED_ALWAYS = ('feature-and-claim', 'claim-strength', 'target-and-control', 'cost-axis',
                   'recovery-cost', 'decision')
VALID_STRENGTH = ('strong', 'moderate', 'informational')
STRONG_ALSO_REQUIRES = ('blind-recovery',)


def parse_sections(text):
  """Map each `<!-- eval:NAME -->` marker to the text between it and the next marker."""
  sections, last_name, last_end = {}, None, 0
  for match in MARKER.finditer(text):
    if last_name is not None:
      sections[last_name] = text[last_end:match.start()]
    last_name, last_end = match.group(1), match.end()
  if last_name is not None:
    sections[last_name] = text[last_end:]
  return sections


def _filled(body):
  return bool(body) and bool(body.strip()) and PLACEHOLDER not in body


def check(text):
  sections = parse_sections(text)
  required = list(REQUIRED_ALWAYS)
  problems = []

  strength = None
  if 'claim-strength' in sections:
    tokens = sections['claim-strength'].split()
    strength = tokens[0].lower().strip('`*_.,') if tokens else None
    if strength and strength not in VALID_STRENGTH:
      problems.append(f"claim-strength is {strength!r}; expected one of {', '.join(VALID_STRENGTH)}")
      strength = None
  if strength == 'strong':
    required += list(STRONG_ALSO_REQUIRES)

  missing = [name for name in required if name not in sections]
  unfilled = [name for name in required if name in sections and not _filled(sections[name])]
  complete = not missing and not unfilled and not problems
  return {'complete': complete, 'claimStrength': strength, 'missing': missing,
          'unfilled': unfilled, 'problems': problems,
          'requiredSections': required, 'foundSections': sorted(sections)}


def render_text(result, path):
  lines = []
  if result['complete']:
    lines.append(f"Strength-evaluation record complete: {path}")
    lines.append(f"  claim strength: {result['claimStrength']}  "
                 f"sections: {len(result['requiredSections'])}/{len(result['requiredSections'])} filled")
    return '\n'.join(lines) + '\n'
  lines.append(f"Strength-evaluation record INCOMPLETE: {path}")
  lines.append("  A candidate strength feature cannot merge without a complete evaluation record "
               "(see docs/strength-evaluation.md).")
  if result['missing']:
    lines.append("  Missing sections (no marker): " + ', '.join(result['missing']))
  if result['unfilled']:
    lines.append(f"  Unfilled sections (empty or still '{PLACEHOLDER}'): " + ', '.join(result['unfilled']))
  for problem in result['problems']:
    lines.append("  Problem: " + problem)
  if result['claimStrength'] == 'strong':
    lines.append("  (claim-strength is 'strong', so a filled blind-recovery section is required.)")
  return '\n'.join(lines) + '\n'


COMPLETE_RECORD = """# Demo feature evaluation

<!-- eval:feature-and-claim -->
The demo feature encodes integer state. Claim: raises recovery cost of arithmetic-heavy methods.

<!-- eval:claim-strength -->
moderate

<!-- eval:target-and-control -->
Target: three state-mutating methods. Control: same build, feature disabled.

<!-- eval:cost-axis -->
Steady-state p50 1.4x, cold-start 3.0x, +48 bytes/tick, output size 1.6x (strength-cost-card.py).

<!-- eval:recovery-cost -->
Behavioral-readability rubric: 0/17 recovered under the structured description. Not scored: analyst
wall-clock, original names, generalization.

<!-- eval:decision -->
Ship with hot-path-avoidance scope guidance.
"""


def self_test():
  ok = check(COMPLETE_RECORD)
  assert ok['complete'] and ok['claimStrength'] == 'moderate', ok

  # Missing a required section.
  no_decision = COMPLETE_RECORD.replace('<!-- eval:decision -->\nShip with hot-path-avoidance scope guidance.\n', '')
  r = check(no_decision)
  assert not r['complete'] and 'decision' in r['missing'], r

  # Present but still a TODO placeholder.
  stub = COMPLETE_RECORD.replace('Ship with hot-path-avoidance scope guidance.', 'TODO: decide')
  r = check(stub)
  assert not r['complete'] and 'decision' in r['unfilled'], r

  # Empty section body.
  empty = COMPLETE_RECORD.replace('Steady-state p50 1.4x, cold-start 3.0x, +48 bytes/tick, output size 1.6x (strength-cost-card.py).', '   ')
  r = check(empty)
  assert not r['complete'] and 'cost-axis' in r['unfilled'], r

  # Strong claim must also carry blind-recovery.
  strong = COMPLETE_RECORD.replace('<!-- eval:claim-strength -->\nmoderate', '<!-- eval:claim-strength -->\nstrong')
  r = check(strong)
  assert not r['complete'] and 'blind-recovery' in r['missing'], r
  strong_ok = strong + '\n<!-- eval:blind-recovery -->\nTwo blind evaluators recovered 17/17 behaviors from the JAR alone.\n'
  r = check(strong_ok)
  assert r['complete'] and r['claimStrength'] == 'strong', r

  # Invalid claim-strength value is a problem.
  bad = COMPLETE_RECORD.replace('moderate', 'super-strong')
  r = check(bad)
  assert not r['complete'] and r['problems'], r

  text = render_text(check(COMPLETE_RECORD), 'demo.md')
  assert 'complete' in text, text
  text = render_text(check(stub), 'demo.md')
  assert 'INCOMPLETE' in text and 'decision' in text, text
  print('self-test OK')
  return 0


def main():
  parser = argparse.ArgumentParser(description=__doc__,
                                   formatter_class=argparse.RawDescriptionHelpFormatter)
  parser.add_argument('record', nargs='?', type=Path, help='path to the evaluation-record markdown')
  parser.add_argument('--json', type=Path, help='write the machine-readable result here')
  parser.add_argument('--self-test', action='store_true', help='run built-in checks and exit')
  args = parser.parse_args()
  if args.self_test:
    return self_test()
  if not args.record:
    parser.error('a record path is required (or use --self-test)')
  if not args.record.is_file():
    sys.stderr.write(f"No such evaluation record: {args.record}\n")
    return 1
  result = check(args.record.read_text())
  if args.json:
    args.json.write_text(json.dumps(result, indent=2) + '\n')
  sys.stdout.write(render_text(result, str(args.record)))
  return 0 if result['complete'] else 1


if __name__ == '__main__':
  raise SystemExit(main())
