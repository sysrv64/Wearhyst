#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Small host checks for the shrink-comparison report parser."""
import importlib.util
import tempfile
import struct
import unittest
import zipfile
from pathlib import Path

SPEC = importlib.util.spec_from_file_location(
    "shrink_report", Path(__file__).with_name("verify-shrunk-release.py")
)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class ShrinkReportTest(unittest.TestCase):
    def make_apk(self, root, entries):
        path = root / "fixture.apk"
        with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for name, value in entries:
                archive.writestr(name, value)
        return path

    def test_bounded_dex_descriptor_reader(self):
        descriptor = b"Lfixture/Entry;"
        header = bytearray(112)
        header[:8] = b"dex\n039\0"
        struct.pack_into("<I", header, 40, 0x12345678)
        struct.pack_into("<II", header, 56, 1, 112)
        struct.pack_into("<II", header, 64, 1, 116)
        struct.pack_into("<II", header, 96, 1, 120)
        dex = header + struct.pack("<II", 152, 0) + bytes(32)
        dex += bytes([len(descriptor)]) + descriptor + b"\0"
        self.assertEqual(MODULE.dex_class_descriptors(dex), {"Lfixture/Entry;"})
        with self.assertRaises(ValueError):
            MODULE.dex_class_descriptors(dex[:130])

    def test_classes_and_assets_are_counted_separately(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = self.make_apk(Path(temp), [
                ("classes.dex", b"dex" * 10),
                ("classes2.dex", b"dex" * 20),
                ("res/raw/key", b"pub-key"),
                ("lib/arm64-v8a/libjni.so", b"elf"),
                ("assets/catalogue.whc", b"catalogue"),
                ("assets/catalogue-revision.txt", b"11\n"),
            ])
            report = MODULE.inspect(apk)
            self.assertEqual(report["entries"]["dex"]["bytes"], 90)
            self.assertEqual(report["entries"]["native"]["bytes"], 3)
            self.assertEqual(report["catalogue_revision"], "11")
            self.assertEqual(report["entries"]["catalogue"]["bytes"], 12)

    def test_pinned_key_survives_resource_renaming(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            key = root / "catalogue_key.der"
            key.write_bytes(b"test-public-catalogue-key" * 3)
            apk = self.make_apk(root, [
                ("classes.dex", b"dex"),
                ("res/AA.der", key.read_bytes()),
            ])
            self.assertEqual(len(MODULE.verify_public_key(apk, key)), 64)
            apk.unlink()
            apk = self.make_apk(root, [
                ("classes.dex", b"dex"),
                ("res/AA.der", b"unrelated"),
            ])
            with self.assertRaises(ValueError):
                MODULE.verify_public_key(apk, key)

    def test_missing_dex_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = self.make_apk(Path(temp), [("res/raw/key", b"pub-key")])
            with self.assertRaises(ValueError):
                MODULE.inspect(apk)

    def test_stale_revision_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = self.make_apk(Path(temp), [
                ("classes.dex", b"dex"),
                ("assets/catalogue-revision.txt", b"11\n"),
            ])
            with self.assertRaises(ValueError):
                MODULE.inspect(apk)


if __name__ == "__main__":
    unittest.main()
