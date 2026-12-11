import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location(
    'residual_leak_scan', Path(__file__).resolve().parents[1] / 'residual-leak-scan.py')
residual_leak_scan = importlib.util.module_from_spec(spec)
spec.loader.exec_module(residual_leak_scan)


class StripJavapHeaderTest(unittest.TestCase):
    def test_drops_javap_own_metadata_lines(self):
        disassembly = (
            'Classfile /tmp/obf-xyz/obfuscated/a/b/Secret.class\n'
            '  Last modified Dec 11, 2026; size 421 bytes\n'
            '  SHA-256 checksum deadbeefcafebabe\n'
            '  Compiled from "Secret.java"\n'
            'public class a.b.Secret {\n'
            '  Code:\n'
            '    0: invokevirtual #4  // Method doThing:()V\n'
            '  SourceFile: "Secret.java"\n'
            '}\n')
        stripped = residual_leak_scan._strip_javap_header(disassembly)
        # The temp path, checksum, size note and "Compiled from" are gone.
        self.assertNotIn('/tmp/obf-xyz', stripped)
        self.assertNotIn('deadbeefcafebabe', stripped)
        self.assertNotIn('Compiled from', stripped)
        self.assertNotIn('Last modified', stripped)
        # Genuine class content stays, including the SourceFile attribute and bytecode references.
        self.assertIn('public class a.b.Secret', stripped)
        self.assertIn('doThing', stripped)
        self.assertIn('SourceFile: "Secret.java"', stripped)


if __name__ == '__main__':
    unittest.main()
