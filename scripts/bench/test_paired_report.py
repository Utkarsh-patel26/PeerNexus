import unittest

from paired_report import render


class PairedReportTest(unittest.TestCase):
    def report(self, *rows):
        return render(dict(size_mb=16, piece_bytes=16384, seeders=2, runs=list(rows)))

    def test_order_and_missing_samples(self):
        text, failed = self.report(
            dict(run=1, client="comparison", seconds=3, ok=True),
            dict(run=1, client="peernexus", seconds=4, ok=True, connect_ms=100),
            dict(run=2, client="peernexus", seconds=2, ok=True, connect_ms=0),
            dict(run=2, client="comparison", seconds=1, ok=True, connect_ms=10))
        self.assertFalse(failed)
        self.assertIn("-33.33% | 2 |", text)
        self.assertIn("0.00 (0.00 to 0.00) | 10.00 (10.00 to 10.00) | n/a | 1 |", text)

    def test_failed_and_unpaired_rows_are_explicit(self):
        text, failed = self.report(
            dict(run=1, client="comparison", seconds=3, ok=False),
            dict(run=1, client="peernexus", seconds=4, ok=True),
            dict(run=2, client="peernexus", seconds=5, ok=True))
        self.assertTrue(failed)
        self.assertIn("Failed or incomplete pairs 1, 2", text)
        self.assertIn("End to end (s) | n/a | n/a | n/a | 0", text)

    def test_duplicate_rows_are_not_pooled(self):
        row = dict(run=1, client="peernexus", seconds=1, ok=True)
        with self.assertRaises(ValueError):
            self.report(row, row)
