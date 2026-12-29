#!/usr/bin/env python3
"""Collect dependency license/notice files for redistribution with the generated JNI AAR."""
import json
import shutil
import sys
from pathlib import Path

metadata = json.loads(Path(sys.argv[1]).read_text())
out = Path(sys.argv[2])
out.mkdir(parents=True, exist_ok=True)
inventory = []
for pkg in sorted(metadata["packages"], key=lambda p: (p["name"], p["version"])):
    name = pkg["name"]
    version = pkg["version"]
    if name == "fastwwf-pack-native":
        continue
    source = Path(pkg["manifest_path"]).parent
    target = out / f"{name}-{version}"
    files = []
    for item in source.iterdir():
        if item.is_file() and item.name.lower().startswith(("license", "copying", "notice", "copyright")):
            target.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(item, target / item.name)
            files.append(item.name)
    if pkg.get("license_file"):
        item = source / pkg["license_file"]
        if item.is_file():
            target.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(item, target / item.name)
            files.append(item.name)
    inventory.append({
        "name": name, "version": version, "spdx": pkg.get("license"),
        "repository": pkg.get("repository"), "notice_files": sorted(set(files))
    })
(out / "cargo-licenses.json").write_text(json.dumps(inventory, indent=2) + "\n")
