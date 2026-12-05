import importlib.util
from pathlib import Path
import tempfile
import json
import unittest

spec = importlib.util.spec_from_file_location(
    'strength_cost_card', Path(__file__).resolve().parents[1] / 'strength-cost-card.py')
cost_card = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cost_card)


class StrengthCostCardTest(unittest.TestCase):
    def test_builtin_self_test_passes(self):
        self.assertEqual(0, cost_card.self_test())

    def test_detects_each_tool_and_rejects_unknown(self):
        self.assertEqual('tick-latency', cost_card.detect_tool({'ratios': {}, 'warmupTicks': 1}))
        self.assertEqual('vm-dispatch', cost_card.detect_tool({'virtualOverOriginal': {}}))
        self.assertEqual('process-cost', cost_card.detect_tool({'medians': {'maxRssKb': 1}}))
        with self.assertRaises(ValueError):
            cost_card.detect_tool({'schemaVersion': 1})

    def test_card_never_emits_a_composite_score_and_reports_gaps(self):
        tick = {'schemaVersion': 3, 'gitCommit': 'c', 'os': 'Linux', 'warmupTicks': 1,
                'medians': {'original': {'coldNs': 10, 'p50Ns': 100, 'p95Ns': 150, 'p99Ns': 200,
                                         'allocatedBytesPerTick': 0.0},
                            'protected': {'coldNs': 30, 'p50Ns': 140, 'p95Ns': 210, 'p99Ns': 300,
                                          'allocatedBytesPerTick': 24.0}},
                'ratios': {'protected': {'coldNs': 3.0, 'p50Ns': 1.4, 'p95Ns': 1.4, 'p99Ns': 1.5}},
                'sizeBytes': {'original': 100, 'protected': 160},
                'sizeRatios': {'original': 1.0, 'protected': 1.6}}
        card = cost_card.build_card('demo', [('tick-latency', tick, 'tick.json')])
        self.assertNotIn('score', card)
        self.assertNotIn('strength', card)
        self.assertEqual(1.4, card['cost']['steadyStateLatencyRatio']['p50'])
        # tick alone cannot measure the engine process footprint: reported as a gap, not invented.
        self.assertIn('processCost', card['gaps'])
        self.assertFalse(card['recoveryCost']['measured'])

    def test_json_output_round_trips(self):
        tick = {'schemaVersion': 3, 'warmupTicks': 1,
                'medians': {'original': {'p50Ns': 1, 'p95Ns': 1, 'p99Ns': 1},
                            'protected': {'p50Ns': 2, 'p95Ns': 2, 'p99Ns': 2}},
                'ratios': {'protected': {'p50Ns': 2.0, 'p95Ns': 2.0, 'p99Ns': 2.0}}}
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / 'tick.json'
            src.write_text(json.dumps(tick))
            inputs = cost_card.load_inputs([src])
            card = cost_card.build_card('f', inputs)
            out = Path(tmp) / 'card.json'
            out.write_text(json.dumps(card))
            self.assertEqual('f', json.loads(out.read_text())['feature'])


if __name__ == '__main__':
    unittest.main()
