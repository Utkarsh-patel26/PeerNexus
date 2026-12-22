"""Regression checks for the local transfer measurements. Run with unittest discovery in scripts/bench."""
import datetime
import hashlib
from pathlib import Path
import tempfile
import unittest

import loopback


class BenchTest(unittest.TestCase):
    def test_paired_artifacts_are_identified_without_saving_local_paths(self):
        with tempfile.TemporaryDirectory() as root:
            first, second = Path(root, "one.jar"), Path(root, "two.jar")
            first.write_bytes(b"old")
            second.write_bytes(b"new")
            args = loopback.argparse.Namespace(jar=str(first), compare_jar=str(second),
                                               qbittorrent=None, compare_max_peers=None)
            self.assertEqual(loopback.artifact_digests(loopback.clients(args)), {
                "peernexus": hashlib.sha256(b"old").hexdigest(),
                "comparison": hashlib.sha256(b"new").hexdigest(),
            })

    def test_paired_jars_share_workload_and_keep_separate_commands(self):
        args = loopback.argparse.Namespace(jar="one.jar", compare_jar="two.jar",
                                           qbittorrent=None, digest=b"same", timeout=42,
                                           max_peers=200, compare_max_peers=80)
        participants = loopback.clients(args)
        self.assertEqual([name for name, _, _ in participants], ["peernexus", "comparison"])
        self.assertEqual([opts.jar for _, _, opts in participants], ["one.jar", "two.jar"])
        self.assertTrue(all(opts.digest == args.digest and opts.timeout == 42
                            for _, _, opts in participants))
        self.assertEqual(args.jar, "one.jar")
        self.assertEqual([opts.max_peers for _, _, opts in participants], [200, 80])

    def test_length_alone_is_not_success(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root, "payload.bin")
            digest = hashlib.sha256(b"abc").digest()
            self.assertFalse(loopback.verified_file(path, digest))
            path.write_bytes(b"abd")
            self.assertFalse(loopback.verified_file(path, digest))
            path.write_bytes(b"abc")
            self.assertTrue(loopback.verified_file(path, digest))

    def test_verification_milestones_are_sorted_and_missing_events_stay_absent(self):
        with tempfile.TemporaryDirectory() as root:
            log = Path(root, "run.log")
            start = datetime.datetime(2025, 1, 2, 12)

            def event(ms):
                stamp = start + datetime.timedelta(milliseconds=ms)
                return stamp.isoformat(" ", timespec="milliseconds") + " Piece verified and marked COMPLETE\n"

            log.write_text("unrelated output\n" + event(250) + event(100) + event(1100))
            result = loopback.milestones(log, start.timestamp(), 4)
            self.assertEqual(result["first_verified_ms"], 100)
            self.assertEqual(result["verified_50_ms"], 250)
            self.assertEqual(result["peak_1s_mib"], 2)
            self.assertNotIn("verified_90_ms", result)
            self.assertNotIn("verified_100_ms", result)
            self.assertNotIn("verified_span_mib_s", result)
            self.assertNotIn("connect_ms", result)

            small = loopback.milestones(log, start.timestamp(), 3, 16384)
            self.assertEqual(small["peak_1s_mib"], 2 / 64)
            self.assertEqual(small["verified_span_mib_s"], 0.03)
            self.assertEqual(small["verified_100_ms"], 1100)

    def test_seeders_count_payload_separately_from_frame_overhead(self):
        class Writer:
            def write(self, frame):
                self.last = frame

        writer = Writer()
        seeders = loopback.loadtest.Seeders(b"data", bytes(20), 1)
        seeders.send_block(writer, bytes(13) + b"data")
        seeders.send_block(writer, bytes(13) + b"xy")
        self.assertEqual(seeders.served, 6)
        self.assertEqual(writer.last[13:], b"xy")


if __name__ == "__main__":
    unittest.main()
