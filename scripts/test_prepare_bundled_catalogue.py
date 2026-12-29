#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Regression tests for optional bundled catalogue staging."""
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("prepare-bundled-catalogue.py")


class OptionalCatalogueTest(unittest.TestCase):
    def run_script(self, *args):
        return subprocess.run(
            [sys.executable, str(SCRIPT), *map(str, args)],
            capture_output=True,
            text=True,
        )

    def test_empty_stage_removes_stale_bundled_catalogue(self):
        with tempfile.TemporaryDirectory() as directory:
            out = Path(directory)
            (out / "catalogue.whc").write_bytes(b"old catalogue")
            (out / "catalogue-revision.txt").write_text("9\n")
            self.assertEqual(self.run_script("--empty", out).returncode, 0)
            self.assertEqual(list(out.iterdir()), [])
            self.assertEqual(self.run_script("--empty", out).returncode, 0)

    def test_empty_mode_does_not_remove_unrelated_files(self):
        with tempfile.TemporaryDirectory() as directory:
            out = Path(directory)
            unrelated = out / "not-generated-by-catalogue-task"
            unrelated.write_bytes(b"preserve")
            self.assertNotEqual(self.run_script("--empty", out).returncode, 0)
            self.assertEqual(unrelated.read_bytes(), b"preserve")

    def test_explicit_missing_is_not_online_only(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            out = root / "output"
            self.assertNotEqual(
                self.run_script(root / "missing.whc", root / "key.der", out).returncode,
                0,
            )
            self.assertFalse(out.exists())

    def test_empty_mode_rejects_explicit_input(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.assertNotEqual(
                self.run_script("--empty", root, "a.whc", "key.der", "out").returncode,
                0,
            )


if __name__ == "__main__":
    unittest.main()
