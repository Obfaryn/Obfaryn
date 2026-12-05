import importlib.util
from pathlib import Path
import tempfile
import subprocess
import sys
import unittest

HERE = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location(
    'strength_evaluation_check', HERE / 'strength-evaluation-check.py')
check_mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_mod)


class StrengthEvaluationCheckTest(unittest.TestCase):
    def test_builtin_self_test_passes(self):
        self.assertEqual(0, check_mod.self_test())

    def test_complete_record_is_complete(self):
        self.assertTrue(check_mod.check(check_mod.COMPLETE_RECORD)['complete'])

    def test_language_neutral_markers_not_heading_text(self):
        # A record with no English headings at all, only markers and Japanese prose, still checks out.
        ja = ('<!-- eval:feature-and-claim -->\n機能と主張。\n'
              '<!-- eval:claim-strength -->\nmoderate\n'
              '<!-- eval:target-and-control -->\n対象と対照。\n'
              '<!-- eval:cost-axis -->\nコスト。\n'
              '<!-- eval:recovery-cost -->\n復元コスト。\n'
              '<!-- eval:decision -->\n採用。\n')
        self.assertTrue(check_mod.check(ja)['complete'])

    def test_exit_code_matches_abi_diff_idiom(self):
        with tempfile.TemporaryDirectory() as tmp:
            complete = Path(tmp) / 'complete.md'
            complete.write_text(check_mod.COMPLETE_RECORD)
            incomplete = Path(tmp) / 'incomplete.md'
            incomplete.write_text('<!-- eval:feature-and-claim -->\nonly this\n')
            script = str(HERE / 'strength-evaluation-check.py')
            self.assertEqual(0, subprocess.run([sys.executable, script, str(complete)]).returncode)
            self.assertEqual(1, subprocess.run([sys.executable, script, str(incomplete)]).returncode)
            # A missing file is a failure, not a crash.
            self.assertEqual(1, subprocess.run(
                [sys.executable, script, str(Path(tmp) / 'nope.md')]).returncode)


if __name__ == '__main__':
    unittest.main()
