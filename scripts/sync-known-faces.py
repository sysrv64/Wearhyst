#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Compatibility command: never generate manifest queries from a catalogue.

The companion's exact queries are frozen for migration from the older direct
APK installations. Current/future owned Push faces are discovered from the
platform, and ADB receives authenticated catalogue identities at runtime.
This script only verifies the observation boundary; it does not edit files.
"""
import argparse
import json
import re
from pathlib import Path
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ANDROID = "{http://schemas.android.com/apk/res/android}"
PACKAGE = re.compile(r"[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+\Z")
FACE_ID = re.compile(r"[a-z0-9]+(?:-[a-z0-9]+)*\Z")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("catalogue", nargs="?", type=Path, help="Optional catalogue identity validation")
    parser.add_argument("--check", action="store_true", help="Compatibility flag; all invocations are check-only")
    args = parser.parse_args()
    manifest = ET.parse(ROOT / "watch/src/main/AndroidManifest.xml").getroot()
    assert all(
        element.get(ANDROID + "name") != "android.permission.QUERY_ALL_PACKAGES"
        for element in manifest.findall("uses-permission")
    )
    queries = manifest.find("queries")
    assert queries is not None
    names = [node.get(ANDROID + "name") for node in queries]
    assert len(names) <= 120 and len(names) == len(set(names))
    assert all(node.tag == "package" for node in queries)
    assert all(name and PACKAGE.fullmatch(name) for name in names)
    assert not (ROOT / "watch/src/main/res/values/observed_packages.xml").exists()
    if args.catalogue:
        source = (args.catalogue / "Wear-Collection-Source").resolve()
        faces = json.loads((source / "catalog.json").read_text())["faces"]
        assert len(faces) <= 256 and len({face["id"] for face in faces}) == len(faces)
        for face in faces:
            ident = face["id"]
            assert FACE_ID.fullmatch(ident)
            metadata = (source / face["metadata"]).resolve()
            assert metadata.is_relative_to(source)
            package = json.loads(metadata.read_text())["package_id"]
            assert PACKAGE.fullmatch(package)
            assert ET.parse(metadata.parent / "AndroidManifest.xml").getroot().get("package") == package
    print(f"Observation boundary verified: {len(names)} frozen legacy queries; no catalogue synchronization needed.")


if __name__ == "__main__":
    main()
