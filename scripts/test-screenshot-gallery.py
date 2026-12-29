#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
import importlib.util
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
import json
import struct

ROOT = Path(__file__).resolve().parent


def module(name, file):
    spec = importlib.util.spec_from_file_location(name, ROOT / file)
    obj = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(obj)
    return obj


fetch = module("fetch_screenshot", "fetch-screenshot-catalogue.py")
gallery = module("gallery", "screenshot-gallery.py")


class SignedReleaseSelectionTest(unittest.TestCase):
    def metadata(self):
        return {
            "tag_name": "v1.11.0",
            "draft": False,
            "prerelease": False,
            "assets": [
                {
                    "name": "wearhyst-13.whc",
                    "size": 4321,
                    "browser_download_url":
                        "https://github.com/sysrv64/wearos-catalogue/releases/download/v1.11.0/wearhyst-13.whc",
                    "digest": "sha256:" + "a" * 64,
                },
                {
                    "name": "wearhyst-14.whc",
                    "size": 5678,
                    "browser_download_url":
                        "https://github.com/sysrv64/wearos-catalogue/releases/download/v1.11.0/wearhyst-14.whc",
                },
            ],
        }

    def test_latest_or_pinned_exact_asset(self):
        self.assertEqual(fetch.choose_asset(self.metadata())[1][0], 14)
        candidate = fetch.choose_asset(self.metadata(), "v1.11.0", "wearhyst-13.whc")[1]
        self.assertEqual(candidate[0], 13)
        self.assertEqual(candidate[-1], "sha256:" + "a" * 64)

    def test_reject_wrong_repository_http_and_path(self):
        for url in (
            "https://github.com/attacker/wearos-catalogue/releases/download/v1.11.0/wearhyst-13.whc",
            "http://github.com/sysrv64/wearos-catalogue/releases/download/v1.11.0/wearhyst-13.whc",
            "https://github.com/sysrv64/wearos-catalogue/releases/download/../wearhyst-13.whc",
            "https://github.com/sysrv64/wearos-catalogue/releases/download/v1.11.0/wearhyst-13.whc?evil=1",
        ):
            metadata = self.metadata()
            metadata["assets"][0]["browser_download_url"] = url
            with self.assertRaises(ValueError):
                fetch.choose_asset(metadata)

    def test_reject_duplicate_old_or_missing_and_malformed_digest(self):
        for mutation in (
            lambda m: m["assets"].append(m["assets"][0]),
            lambda m: m.update(assets=[]),
            lambda m: m["assets"][0].update(digest="sha256:wrong"),
            lambda m: m["assets"][0].update(size=fetch.MAX_ASSET + 1),
            lambda m: m.update(draft=True),
        ):
            metadata = self.metadata()
            mutation(metadata)
            with self.assertRaises(ValueError):
                fetch.choose_asset(metadata)
        with self.assertRaises(ValueError):
            fetch.choose_asset(self.metadata(), expected_tag="other-tag")
        with self.assertRaises(ValueError):
            fetch.choose_asset(self.metadata(), expected_name="wearhyst-9.whc")


class GalleryInstallTest(unittest.TestCase):
    @staticmethod
    def header_fixture(label):
        # Unit test of path/inventory/digest gating only. Genuine WebP
        # decoding/encoding is exercised on real Compose frames in the workflow.
        data = b"WEBP" + label.encode().ljust(16, b"0")
        return b"RIFF" + struct.pack("<I", len(data)) + data

    def artifact(self, root):
        root.mkdir()
        manifest = {
            "schema": 1,
            "capture": "Robolectric API-36 native graphics; actual Compose UI",
            "catalogue_revision": 13,
            "catalogue_sha256": "a" * 64,
            "screenshots": {},
        }
        for name in gallery.CAPTURES:
            p = root / name
            p.write_bytes(self.header_fixture(name))
            manifest["screenshots"][name] = gallery.digest(p)
        (root / gallery.MANIFEST).write_text(json.dumps(manifest))

    def test_install_changes_only_allowlist_and_noop_identical(self):
        with TemporaryDirectory() as td:
            root = Path(td)
            source, dest = root / "artifact", root / "docs"
            self.artifact(source)
            dest.mkdir()
            unrelated = dest / "do-not-touch.txt"
            unrelated.write_text("preserve")
            gallery.install(source, dest)
            times = {p: p.stat().st_mtime_ns for p in dest.glob("*.webp")}
            gallery.install(source, dest)
            self.assertEqual(times, {p: p.stat().st_mtime_ns for p in dest.glob("*.webp")})
            self.assertEqual(unrelated.read_text(), "preserve")

    def test_reject_extra_and_digest_mismatch_before_writing(self):
        with TemporaryDirectory() as td:
            root = Path(td)
            source, dest = root / "artifact", root / "docs"
            self.artifact(source)
            extra = source / "unexpected"
            extra.write_text("no")
            with self.assertRaises(ValueError):
                gallery.install(source, dest)
            self.assertFalse(dest.exists())
            extra.unlink()
            victim = source / "detail.webp"
            victim.write_bytes(self.header_fixture("changed"))
            with self.assertRaises(ValueError):
                gallery.install(source, dest)
            self.assertFalse(dest.exists())


if __name__ == "__main__":
    unittest.main()
