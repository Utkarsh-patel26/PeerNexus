"""Regression tests for collecting diagnostics without losing long-run measurements."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch

import idle


class IdleDiagnosticsTest(unittest.TestCase):
    def test_timeout_is_distinct_from_process_exit(self):
        child = Mock(pid=123)
        child.poll.return_value = None
        with patch.object(idle.subprocess, "check_output", side_effect=subprocess.TimeoutExpired("jcmd", 30)):
            result = idle.live_heap(child)
            self.assertIn("heap_error", result)
            self.assertNotIn("live_bytes", result)
            child.poll.side_effect = [None, 1]
            with self.assertRaisesRegex(RuntimeError, "exited"):
                idle.live_heap(child)

    def test_incomplete_heap_fails_after_saving_all_trials(self):
        with tempfile.TemporaryDirectory() as folder:
            out = Path(folder, "samples.json")
            samples = [{"cycle": 1, "heap_error": "timeout"}, {"cycle": 2, "live_bytes": 123}]
            with patch("sys.argv", ["idle.py", "fixture.jar", "--runs", "2", "--out", str(out)]), \
                    patch.object(idle, "trial", return_value={"history": samples}), patch("builtins.print"):
                with self.assertRaisesRegex(SystemExit, "Incomplete heap diagnostics"):
                    idle.main()
            results = json.loads(out.read_text())
            self.assertEqual(len(results), 2)
            self.assertEqual(results[-1]["history"], samples)


if __name__ == "__main__":
    unittest.main()
