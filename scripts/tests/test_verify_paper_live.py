import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location(
    'verify_paper_live', Path(__file__).resolve().parents[1] / 'verify-paper-live.py')
verify_paper_live = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verify_paper_live)


class ProblemsTest(unittest.TestCase):
    def test_matches_paper_console_error_formats(self):
        error_lines = [
            '[12:00:01 ERROR]: Something broke',
            '[12:00:01] [Server thread/ERROR]: Something broke',
            '[12:00:01 SEVERE]: Legacy level',
            '[Server thread/FATAL]: Hard stop',
            'Could not load plugin',
            'Error occurred while enabling MyPlugin',
        ]
        self.assertEqual(error_lines, verify_paper_live.problems(error_lines))

    def test_ignores_non_error_lines(self):
        clean = [
            '[12:00:01 INFO]: Done (1.234s)! For help, type "help"',
            '[12:00:01 WARN]: harmless deprecation notice',
            'OBFPROBE listener-ok',
            'ERRORS=0 in the summary table',  # no bracket/level shape
        ]
        self.assertEqual([], verify_paper_live.problems(clean))


if __name__ == '__main__':
    unittest.main()
