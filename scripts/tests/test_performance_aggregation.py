"""Unit checks for the pure aggregation in the performance scripts (no JVM/Gradle build).

run.py and virtualization.py do their JVM forking and Gradle build in main(); the number-crunching
that turns per-fork samples into the medians/ratios/prelink/group-sweep figures a strength-cost card
reads is factored into module-level functions so it can be checked here and in each script's
--self-test. This guards the aggregation (and its honesty constraints: a behavioural divergence is a
hard failure, prelink is reported as front-loaded site-bounded cost and is absent when unmeasured)
against silent drift, which the JVM benchmarks -- too slow and host-sensitive for push/PR CI -- do
not cover."""
import importlib.util
import tempfile
import unittest
import zipfile
from pathlib import Path

PERF = Path(__file__).resolve().parents[1] / 'performance'


def _load(name):
  spec = importlib.util.spec_from_file_location(f'perf_{name}', PERF / f'{name}.py')
  module = importlib.util.module_from_spec(spec)
  spec.loader.exec_module(module)
  return module


run = _load('run')
virt = _load('virtualization')
enc = _load('encryption')


def _tick(cold, p50, bits, prelink_ns=0, sites=0):
  return {'warmupActualTicks': 1, 'prelinkNs': prelink_ns, 'prelinkedSites': sites, 'coldNs': cold,
          'p50Ns': p50, 'p95Ns': p50 + 10, 'p99Ns': p50 + 20, 'maxNs': p50 + 50,
          'allocatedBytesPerTick': 0.0, 'checksum': 1.0, 'checksumBits': bits}


def _vm(cold, p50, checksum):
  return {'warmupActualCalls': 1, 'coldNs': cold, 'p50Ns': p50, 'p95Ns': p50 + 5, 'p99Ns': p50 + 9,
          'maxNs': p50 + 20, 'allocatedBytesPerCall': 40.0, 'checksum': checksum, 'sink': 7}


class TickAggregationTest(unittest.TestCase):
  def test_builtin_self_test_passes(self):
    self.assertEqual(0, run.self_test())

  def test_prelink_is_front_loaded_site_bounded_cost(self):
    results = {
      'original': [_tick(1000, 100, 42), _tick(1100, 120, 42)],
      'protected': [_tick(3000, 140, 42), _tick(3200, 160, 42)],
      'prepared': [_tick(2000, 140, 42, prelink_ns=9000, sites=30), _tick(2200, 160, 42, prelink_ns=9000, sites=30)],
    }
    _, ratios, size_ratios, prelink = run.aggregate(results, {'original': 1000, 'protected': 1600, 'prepared': 1650})
    self.assertEqual(1.6, size_ratios['protected'])
    self.assertAlmostEqual(150 / 110, ratios['protected']['p50Ns'])
    self.assertEqual(30, prelink['prelinkedSites'])
    self.assertEqual(300.0, prelink['nsPerSite'])  # 9000ns / 30 sites
    # The prelinked build's first call is cheaper than the un-prelinked 'protected' build's -- cost
    # was front-loaded into prelinkNs, not removed. The note must say so, never claim elimination.
    self.assertLess(prelink['coldRatioVsProtected'], 1.0)
    self.assertIn('does not remove', prelink['note'])

  def test_prelink_absent_when_unmeasured(self):
    results = {'original': [_tick(1000, 100, 42)], 'protected': [_tick(3000, 140, 42)]}
    self.assertIsNone(run.aggregate(results, {'original': 1000})[3])

  def test_behavior_divergence_is_a_hard_failure(self):
    results = {'original': [_tick(1000, 100, 42)], 'protected': [_tick(3000, 140, 99)]}
    with self.assertRaises(RuntimeError):
      run.aggregate(results, {'original': 1000, 'protected': 1600})


class VmAggregationTest(unittest.TestCase):
  def test_builtin_self_test_passes(self):
    self.assertEqual(0, virt.self_test())

  def test_cold_is_a_reported_ratio(self):
    results = {'hot': {'original': [_vm(500, 10, 7), _vm(540, 12, 7)],
                       'virtual': [_vm(2000, 140, 7), _vm(2200, 160, 7)]}}
    _, ratios = virt.aggregate(results, ['hot'])
    self.assertEqual(2100 / 520, ratios['hot']['coldNs'])
    self.assertEqual(150 / 11, ratios['hot']['p50Ns'])

  def test_class_entries_counts_only_classes(self):
    with tempfile.TemporaryDirectory() as tmp:
      jar = Path(tmp) / 'a.jar'
      with zipfile.ZipFile(jar, 'w') as archive:
        archive.writestr('bench/Workload.class', b'')
        archive.writestr('bench/V0.class', b'')
        archive.writestr('META-INF/MANIFEST.MF', b'Manifest-Version: 1.0\n')
      self.assertEqual(2, virt.class_entries(jar))


class EncryptionAggregationTest(unittest.TestCase):
  def test_builtin_self_test_passes(self):
    self.assertEqual(0, enc.self_test())

  def test_ratios_are_against_plain_and_exclude_the_baseline(self):
    results = {'text': {
      'plain': [_vm(500, 10, 7), _vm(540, 12, 7)],
      'encrypted': [_vm(3000, 300, 7), _vm(3200, 320, 7)],
      'hotpath': [_vm(520, 11, 7), _vm(560, 13, 7)],
    }}
    _, ratios = enc.aggregate(results, ['text'])
    self.assertEqual(310 / 11, ratios['text']['encrypted']['p50Ns'])  # per-call decode cost
    self.assertEqual(3100 / 520, ratios['text']['encrypted']['coldNs'])
    self.assertNotIn('plain', ratios['text'])  # the baseline is not divided by itself
    self.assertAlmostEqual(12 / 11, ratios['text']['hotpath']['p50Ns'])  # @HotPath control tracks plain

  def test_behavior_divergence_is_a_hard_failure(self):
    results = {'text': {'plain': [_vm(500, 10, 1)], 'encrypted': [_vm(3000, 300, 2)]}}
    with self.assertRaises(RuntimeError):
      enc.aggregate(results, ['text'])


if __name__ == '__main__':
  unittest.main()
