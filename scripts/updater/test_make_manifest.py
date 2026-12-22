import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("make_manifest", os.path.join(os.path.dirname(__file__), "make-manifest.py"))
mm = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mm)


class ManifestTest(unittest.TestCase):
    def test_every_platform_gets_its_package_and_signature(self):
        with tempfile.TemporaryDirectory() as d:
            for name, sig in [("PeerNexus_1.0.1_x64-setup.exe", "SIGW"), ("PeerNexus_1.0.1_amd64.AppImage", "SIGL"),
                              ("PeerNexus_aarch64-apple-darwin.app.tar.gz", "SIGA"), ("PeerNexus_x86_64-apple-darwin.app.tar.gz", "SIGI")]:
                Path(d, name).write_text("x", encoding="utf-8")
                Path(d, name + ".sig").write_text(sig + "\n", encoding="utf-8")
            Path(d, "PeerNexus_1.0.1_amd64.deb").write_text("x", encoding="utf-8")  # not an update package
            m = mm.build(d, "1.0.1", "v1.0.1", "notes")
            self.assertEqual(sorted(m["platforms"]), ["darwin-aarch64", "darwin-x86_64", "linux-x86_64", "windows-x86_64"])
            self.assertEqual(m["platforms"]["windows-x86_64"]["signature"], "SIGW")
            self.assertTrue(m["platforms"]["linux-x86_64"]["url"].endswith("/releases/download/v1.0.1/PeerNexus_1.0.1_amd64.AppImage"))
            self.assertEqual(m["version"], "1.0.1")
            json.dumps(m)

    def test_without_signatures_there_is_no_manifest(self):
        with tempfile.TemporaryDirectory() as d:
            Path(d, "PeerNexus_1.0.1_x64-setup.exe").write_text("x", encoding="utf-8")
            self.assertIsNone(mm.build(d, "1.0.1", "v1.0.1"))

    def test_a_signature_without_its_package_is_ignored(self):
        with tempfile.TemporaryDirectory() as d:
            Path(d, "PeerNexus_1.0.1_x64-setup.exe.sig").write_text("S", encoding="utf-8")
            self.assertIsNone(mm.build(d, "1.0.1", "v1.0.1"))


if __name__ == "__main__":
    unittest.main()
