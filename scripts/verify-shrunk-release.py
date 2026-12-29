#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Compare unminified and optimized APKs built from the same source/asset input.

This static gate establishes size and mapping evidence, not runtime behavior.
Do not publish the mapping file or the unminified comparison APK.
"""
import argparse
import hashlib
import json
import re
import subprocess
import struct
import zipfile
from pathlib import Path


def sha256(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inspect(apk: Path) -> dict:
    totals = {
        name: {"bytes": 0, "compressed_bytes": 0}
        for name in ("dex", "resources", "native", "catalogue", "other")
    }
    with zipfile.ZipFile(apk) as archive:
        entries = archive.infolist()
        names = {entry.filename for entry in entries}
        if len(entries) != len(names):
            raise ValueError(f"Duplicate APK entries: {apk}")
        for entry in entries:
            name = entry.filename
            if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name):
                category = "dex"
            elif name == "resources.arsc" or name.startswith("res/"):
                category = "resources"
            elif name.startswith("lib/"):
                category = "native"
            elif name in ("assets/catalogue.whc", "assets/catalogue-revision.txt"):
                category = "catalogue"
            else:
                category = "other"
            totals[category]["bytes"] += entry.file_size
            totals[category]["compressed_bytes"] += entry.compress_size
        if totals["dex"]["bytes"] == 0:
            raise ValueError(f"No DEX in application APK: {apk}")
        catalogue = None
        revision = None
        if "assets/catalogue.whc" in names:
            with archive.open("assets/catalogue.whc") as stream:
                catalogue = hashlib.file_digest(stream, "sha256").hexdigest()
            revision = archive.read("assets/catalogue-revision.txt").decode().strip()
        elif "assets/catalogue-revision.txt" in names:
            raise ValueError("Revision asset exists without catalogue")
    return {
        "apk": apk.name,
        "sha256": sha256(apk),
        "apk_bytes": apk.stat().st_size,
        "catalogue_sha256": catalogue,
        "catalogue_revision": revision,
        "entries": totals,
    }


def dex_class_descriptors(data: bytes) -> set[str]:
    """Read DEX class_def descriptors without running any application code."""
    if len(data) < 112 or data[:4] != b"dex\n":
        raise ValueError("Invalid DEX header")
    endian = struct.unpack_from("<I", data, 40)[0]
    if endian != 0x12345678:
        raise ValueError("Unexpected DEX endian tag")
    string_count, string_start = struct.unpack_from("<II", data, 56)
    type_count, type_start = struct.unpack_from("<II", data, 64)
    class_count, class_start = struct.unpack_from("<II", data, 96)
    for count, start, width in (
        (string_count, string_start, 4),
        (type_count, type_start, 4),
        (class_count, class_start, 32),
    ):
        if start > len(data) or count * width > len(data) - start:
            raise ValueError("Invalid DEX table bounds")
    result = set()
    for index in range(class_count):
        type_index = struct.unpack_from("<I", data, class_start + 32 * index)[0]
        if type_index >= type_count:
            raise ValueError("Invalid DEX class descriptor type index")
        string_index = struct.unpack_from("<I", data, type_start + 4 * type_index)[0]
        if string_index >= string_count:
            raise ValueError("Invalid DEX descriptor string index")
        offset = struct.unpack_from("<I", data, string_start + 4 * string_index)[0]
        # string_data_item starts with an unsigned LEB128 UTF-16 length.
        for _ in range(5):
            if offset >= len(data):
                raise ValueError("Invalid DEX string data")
            byte = data[offset]
            offset += 1
            if byte & 0x80 == 0:
                break
        else:
            raise ValueError("Invalid DEX string length")
        end = data.find(b"\0", offset)
        if end < 0:
            raise ValueError("Unterminated DEX descriptor")
        result.add(data[offset:end].decode("utf-8", errors="replace"))
    return result


def verify_entry_points(apk: Path, app: str) -> dict:
    if app == "phone":
        required = {
            "Lstudio/sysrv/wearhyst/MainActivity;",
            "Lstudio/sysrv/wearhyst/Home;",
            "Lorg/conscrypt/Conscrypt;",
            "Lorg/conscrypt/NativeCrypto;",
            "Lorg/apache/xerces/jaxp/validation/XMLSchema11Factory;",
            "Lorg/apache/xerces/jaxp/validation/XMLSchemaFactory;",
        }
    else:
        required = {
            "Lstudio/sysrv/wearhyst/WatchActivity;",
            "Lstudio/sysrv/wearhyst/Bridge;",
            "Lstudio/sysrv/wearhyst/runtime/CountdownDataSource;",
            "Lstudio/sysrv/wearhyst/runtime/CountdownConfigActivity;",
            "Lstudio/sysrv/wearhyst/runtime/CountdownTapActivity;",
        }
    with zipfile.ZipFile(apk) as archive:
        classes = set()
        for name in archive.namelist():
            if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name):
                classes.update(dex_class_descriptors(archive.read(name)))
        if not required <= classes:
            raise ValueError(f"Shrinker removed critical entry points: {sorted(required - classes)}")
        if app == "phone":
            service = archive.read("META-INF/services/javax.xml.validation.SchemaFactory").decode()
            providers = set(service.split())
            if not {
                "org.apache.xerces.jaxp.validation.XMLSchema11Factory",
                "org.apache.xerces.jaxp.validation.XMLSchemaFactory",
            } <= providers:
                raise ValueError("Missing JAXP XML Schema provider registration")
            if not any(
                name.startswith("lib/") and name.endswith("/libconscrypt_jni.so")
                for name in archive.namelist()
            ):
                raise ValueError("Missing native Conscrypt library")
    return {"dex_classes": len(classes), "verified_entry_points": sorted(required)}


def identity(apk: Path, aapt2: Path) -> str:
    run = subprocess.run(
        [str(aapt2), "dump", "badging", str(apk)],
        check=True,
        capture_output=True,
        text=True,
        timeout=120,
    )
    return "\n".join(
        line for line in run.stdout.splitlines()
        if line.startswith(("package:", "sdkVersion:", "targetSdkVersion:"))
    )


def verify_public_key(apk: Path, public_key: Path) -> str:
    key = public_key.read_bytes()
    if not 32 <= len(key) <= 4096:
        raise ValueError("Invalid pinned catalogue key size")
    with zipfile.ZipFile(apk) as archive:
        # Resource optimization may rename the raw file's physical ZIP path;
        # the DER payload must still match exactly.
        matches = [
            entry.filename for entry in archive.infolist()
            if entry.file_size == len(key) and archive.read(entry) == key
        ]
    if len(matches) != 1:
        raise ValueError("Expected exactly one matching pinned catalogue public key")
    return hashlib.sha256(key).hexdigest()


def verify_candidate(
    after: Path,
    mapping: Path,
    aapt2: Path,
    app: str,
    public_key: Path | None = None,
) -> dict:
    optimized = inspect(after)
    apk_identity = identity(after, aapt2)
    if not apk_identity.startswith("package: name='studio.sysrv.wearhyst'"):
        raise ValueError("Unexpected application package")
    if app == "watch" and optimized["catalogue_sha256"] is not None:
        raise ValueError("The companion must not bundle the catalogue")
    pinned_key = None
    if app == "phone":
        if public_key is None:
            raise ValueError("Phone verification requires the expected public catalogue key")
        pinned_key = verify_public_key(after, public_key)
    lines = mapping.read_text().splitlines()
    if not any(line.startswith("# compiler: R8") for line in lines):
        raise ValueError("Expected actual R8 mapping evidence")
    class_maps = [
        line for line in lines
        if re.fullmatch(r"[^ #].+ -> .+:$", line)
    ]
    renamed = sum(
        line.split(" -> ", 1)[0] != line.split(" -> ", 1)[1][:-1]
        for line in class_maps
    )
    if renamed == 0:
        raise ValueError("R8 mapping contains no obfuscated classes")
    if app == "phone" and (
        "studio.sysrv.wearhyst.Home -> studio.sysrv.wearhyst.Home:" not in class_maps
    ):
        raise ValueError("Home ViewModel name must remain stable")
    return {
        "status": "HOST_PASS",
        "scope": "APK identity, catalogue trust key, DEX entry points and R8 mapping; no comparison or device runtime claim",
        "app": app,
        "entry_points": verify_entry_points(after, app),
        "optimized": optimized,
        "mapping_sha256": sha256(mapping),
        "catalogue_public_key_sha256": pinned_key,
        "mapping_classes": len(class_maps),
        "renamed_classes": renamed,
    }


def compare(
    before: Path,
    after: Path,
    mapping: Path,
    aapt2: Path,
    app: str,
    public_key: Path | None = None,
) -> dict:
    data = verify_candidate(after, mapping, aapt2, app, public_key)
    original, optimized = inspect(before), data["optimized"]
    if identity(before, aapt2) != identity(after, aapt2):
        raise ValueError("APK identity differs; compare equivalent builds")
    if (original["catalogue_sha256"], original["catalogue_revision"]) != (
        optimized["catalogue_sha256"], optimized["catalogue_revision"]
    ):
        raise ValueError("Catalogue bytes differ; not an equivalent build")
    if app == "phone":
        assert public_key is not None
        if verify_public_key(before, public_key) != data["catalogue_public_key_sha256"]:
            raise ValueError("Pinned key changed")
    saved = original["apk_bytes"] - optimized["apk_bytes"]
    dex_saved = (
        original["entries"]["dex"]["bytes"]
        - optimized["entries"]["dex"]["bytes"]
    )
    if dex_saved <= 0 or saved <= 0:
        raise ValueError("Optimized build did not reduce DEX and full APK sizes")
    data.update({
        "scope": "APK identity, exact catalogue and trusted public key, DEX entry points, R8 mapping and size; no device runtime claim",
        "baseline": original,
        "saved_apk_bytes": saved,
        "saved_dex_bytes": dex_saved,
    })
    return data


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("app", choices=("phone", "watch"))
    parser.add_argument("before", type=Path, help="Equivalent baseline APK, or - for candidate-only verification")
    parser.add_argument("after", type=Path)
    parser.add_argument("--mapping", type=Path, required=True)
    parser.add_argument("--aapt2", type=Path, required=True)
    parser.add_argument("--public-key", type=Path, help="Pinned catalogue DER (required for phone)")
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    if str(args.before) == "-":
        data = verify_candidate(
            args.after, args.mapping, args.aapt2, args.app, args.public_key
        )
    else:
        data = compare(
            args.before, args.after, args.mapping, args.aapt2, args.app, args.public_key
        )
    with args.report.open("x") as stream:
        json.dump(data, stream, indent=2)
        stream.write("\n")
    if "saved_apk_bytes" in data:
        print(f"HOST_PASS: {args.app} APK saved {data['saved_apk_bytes']:,} bytes")
    else:
        print(f"HOST_PASS: {args.app} minified APK {data['optimized']['apk_bytes']:,} bytes; no baseline")


if __name__ == "__main__":
    main()
