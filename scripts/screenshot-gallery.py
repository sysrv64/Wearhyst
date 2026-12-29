#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Assemble only verified, lossless README screenshots from real Compose test captures."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import zipfile

CAPTURES = {
    "catalogue.webp": "catalogue-before-first-watch.png",
    "filters.webp": "catalogue-filters.png",
    "detail.webp": "catalogue-offline-detail.png",
    "palette.webp": "palette-editor-selected.png",
    "economy.webp": "economy-build-settings.png",
}
MANIFEST = "gallery-provenance.json"
MAX_IMAGE = 12 * 1024 * 1024


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def regular(path):
    return path.is_file() and not path.is_symlink()


def validate_png(path):
    if not regular(path) or not 64 <= path.stat().st_size <= MAX_IMAGE:
        raise ValueError(f"Missing or oversized Compose capture: {path.name}")
    with path.open("rb") as f:
        header = f.read(24)
    if header[:8] != b"\x89PNG\r\n\x1a\n" or header[12:16] != b"IHDR":
        raise ValueError(f"Not a PNG: {path.name}")
    width, height = struct.unpack(">II", header[16:24])
    if not 240 <= width <= 4096 or not 200 <= height <= 4096:
        raise ValueError(f"Unexpected screenshot dimensions: {width}x{height}")


def validate_webp(path):
    if not regular(path) or not 24 <= path.stat().st_size <= MAX_IMAGE:
        raise ValueError(f"Missing or oversized screenshot: {path.name}")
    with path.open("rb") as f:
        header = f.read(12)
    if (
        header[:4] != b"RIFF" or header[8:12] != b"WEBP"
        or struct.unpack("<I", header[4:8])[0] + 8 != path.stat().st_size
    ):
        raise ValueError(f"Not a complete WebP: {path.name}")


def decode(tool, source, output):
    subprocess.run([str(tool), "-quiet", "-pam", str(source), "-o", str(output)], check=True)
    with output.open("rb") as f:
        header = f.read(1024)
    if not header.startswith(b"P7\n"):
        raise ValueError("Unexpected decoded screenshot")
    return digest(output)


def render(captures, destination, existing, tools, catalogue):
    if destination.exists():
        raise ValueError("Screenshot output directory already exists")
    if not regular(catalogue):
        raise ValueError("A verified signed catalogue is required for actual screenshot evidence")
    with zipfile.ZipFile(catalogue) as archive:
        revision_line = archive.open("WHC1").readline(100).decode("utf-8").strip()
    if not re.fullmatch(r"WHC1 [1-9][0-9]*", revision_line):
        raise ValueError("Invalid signed catalogue revision")
    revision = int(revision_line.split()[1])
    cwebp, dwebp = tools / "cwebp", tools / "dwebp"
    if not regular(cwebp) or not regular(dwebp):
        raise ValueError("Pinned cwebp/dwebp tools not found")
    for name in CAPTURES.values():
        validate_png(captures / name)
    # A separate modal can accidentally capture the obscured catalogue root.
    # Never silently publish duplicate screenshots for different screens.
    if len({digest(captures / name) for name in CAPTURES.values()}) != len(CAPTURES):
        raise ValueError("Distinct manager screens produced duplicate PNG captures")
    destination.mkdir(parents=True)
    try:
        with tempfile.TemporaryDirectory() as folder:
            temp = Path(folder)
            checksums = {}
            for name, capture in CAPTURES.items():
                candidate = temp / name
                subprocess.run(
                    [
                        str(cwebp), "-quiet", "-lossless", "-exact", "-m", "6",
                        str(captures / capture), "-o", str(candidate),
                    ], check=True,
                )
                validate_webp(candidate)
                current = existing / name
                selected = candidate
                if regular(current):
                    validate_webp(current)
                    # Preserve old bytes for pixel-identical captures even if
                    # encoder metadata/compression changed.
                    if decode(dwebp, candidate, temp / "candidate.pam") == decode(
                        dwebp, current, temp / "current.pam"
                    ):
                        selected = current
                shutil.copyfile(selected, destination / name)
                checksums[name] = digest(destination / name)
        if len(set(checksums.values())) != len(CAPTURES):
            raise ValueError("Distinct manager screens produced duplicate WebP captures")
        manifest = {
            "schema": 1,
            "capture": "Robolectric API-36 native graphics; actual Compose UI",
            "catalogue_revision": revision,
            "catalogue_sha256": digest(catalogue),
            "screenshots": checksums,
        }
        (destination / MANIFEST).write_text(json.dumps(manifest, indent=2) + "\n")
    except Exception:
        shutil.rmtree(destination)
        raise
    print(f"Created {len(CAPTURES)} validated README screenshots for catalogue revision {revision}")


def install(source, destination):
    if source.is_symlink() or destination.is_symlink():
        raise ValueError("Refusing symlinked screenshot directories")
    expected = set(CAPTURES) | {MANIFEST}
    if {p.name for p in source.iterdir()} != expected:
        raise ValueError("Unexpected screenshot artifact inventory")
    manifest_file = source / MANIFEST
    if not regular(manifest_file) or manifest_file.stat().st_size > 32768:
        raise ValueError("Invalid screenshot manifest")
    manifest = json.loads(manifest_file.read_text())
    if (
        manifest.get("schema") != 1
        or manifest.get("capture") != "Robolectric API-36 native graphics; actual Compose UI"
        or type(manifest.get("catalogue_revision")) is not int
        or manifest["catalogue_revision"] < 9
        or not re.fullmatch(r"[a-f0-9]{64}", manifest.get("catalogue_sha256", ""))
        or not isinstance(manifest.get("screenshots"), dict)
        or set(manifest["screenshots"]) != set(CAPTURES)
        or len(set(manifest["screenshots"].values())) != len(CAPTURES)
    ):
        raise ValueError("Unexpected screenshot provenance")
    # Validate the entire artifact before writing any file.
    for name in CAPTURES:
        validate_webp(source / name)
        if digest(source / name) != manifest["screenshots"][name]:
            raise ValueError(f"Screenshot digest mismatch: {name}")
        target = destination / name
        if (target.exists() and not regular(target)) or target.is_symlink():
            raise ValueError(f"Unexpected screenshot destination: {name}")
    destination.mkdir(parents=True, exist_ok=True)
    changed = 0
    for name in CAPTURES:
        target = destination / name
        if target.exists() and digest(target) == manifest["screenshots"][name]:
            continue
        with tempfile.NamedTemporaryFile(dir=destination, delete=False) as stream:
            temp = Path(stream.name)
        try:
            shutil.copyfile(source / name, temp)
            temp.chmod(0o644)
            os.replace(temp, target)
        finally:
            temp.unlink(missing_ok=True)
        changed += 1
    print(f"Gallery update: {changed}/{len(CAPTURES)} screenshot files changed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    generate = actions.add_parser("render")
    generate.add_argument("captures", type=Path)
    generate.add_argument("destination", type=Path)
    generate.add_argument("existing", type=Path)
    generate.add_argument("tools", type=Path)
    generate.add_argument("catalogue", type=Path)
    apply = actions.add_parser("install")
    apply.add_argument("source", type=Path)
    apply.add_argument("destination", type=Path)
    args = parser.parse_args()
    if args.action == "render":
        render(args.captures, args.destination, args.existing, args.tools, args.catalogue)
    else:
        install(args.source, args.destination)


if __name__ == "__main__":
    main()
