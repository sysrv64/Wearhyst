#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Fetch only signed public catalogue data for the offline screenshot test harness."""

import argparse
import hashlib
import importlib.util
import json
import re
import tempfile
from pathlib import Path
from urllib.parse import quote, unquote, urlsplit
from urllib.request import Request, HTTPRedirectHandler, build_opener

REPO = "sysrv64/wearos-catalogue"
MAX_METADATA = 2 * 1024 * 1024
MAX_ASSET = 192 * 1024 * 1024
ASSET = re.compile(r"wearhyst-([1-9][0-9]{0,18})\.whc")
SHA = re.compile(r"[a-f0-9]{64}")
REDIRECT_HOSTS = {"github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"}


class ReleaseRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        url = urlsplit(newurl)
        if url.scheme != "https" or url.hostname not in REDIRECT_HOSTS:
            raise ValueError("Unapproved release asset redirect")
        if url.username or url.password or url.port not in (None, 443):
            raise ValueError("Invalid release asset redirect")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def choose_asset(metadata, expected_tag="", expected_name=""):
    tag = metadata.get("tag_name")
    if not isinstance(tag, str) or not 1 <= len(tag) <= 128:
        raise ValueError("Invalid catalogue release tag")
    if expected_tag and tag != expected_tag:
        raise ValueError("Release tag does not match the selected tag")
    if metadata.get("draft") is not False or metadata.get("prerelease") is not False:
        raise ValueError("Screenshot refresh requires a published stable catalogue")
    assets = metadata.get("assets")
    if not isinstance(assets, list) or len(assets) > 1000:
        raise ValueError("Invalid release asset list")
    candidates = []
    for item in assets:
        if not isinstance(item, dict):
            raise ValueError("Invalid release asset metadata")
        name = item.get("name")
        match = ASSET.fullmatch(name) if isinstance(name, str) else None
        if not match or (expected_name and name != expected_name):
            continue
        size = item.get("size")
        url = urlsplit(item.get("browser_download_url", ""))
        expected_path = f"/{REPO}/releases/download/{tag}/{name}"
        if type(size) is not int or not 128 <= size <= MAX_ASSET:
            raise ValueError("Catalogue asset size exceeds the approved limit")
        if (
            url.scheme != "https" or url.hostname != "github.com" or url.port is not None
            or url.username or url.password or url.query or url.fragment
            or unquote(url.path) != expected_path
            or any(part in {".", ".."} or "\\" in part for part in unquote(url.path).split("/"))
        ):
            raise ValueError("Unexpected catalogue asset URL")
        digest = item.get("digest")
        if digest is not None and (
            not isinstance(digest, str) or not digest.startswith("sha256:")
            or not SHA.fullmatch(digest[7:])
        ):
            raise ValueError("Invalid GitHub catalogue digest")
        candidates.append((int(match.group(1)), name, item["browser_download_url"], size, digest))
    if not candidates:
        raise ValueError("No signed wearhyst-<revision>.whc in the selected catalogue release")
    revisions = [item[0] for item in candidates]
    if len(revisions) != len(set(revisions)):
        raise ValueError("Duplicate catalogue asset revision")
    candidate = max(candidates)
    if candidate[0] < 9 or candidate[0] > (1 << 63) - 1:
        raise ValueError("Catalogue revision is outside the manager's supported range")
    return tag, candidate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--tag", default="")
    parser.add_argument("--asset", default="")
    parser.add_argument("--sha256", default="")
    args = parser.parse_args()
    if args.tag and not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._/-]{0,127}", args.tag):
        parser.error("Invalid release tag")
    if args.asset and not ASSET.fullmatch(args.asset):
        parser.error("Expected exact wearhyst-<revision>.whc asset name")
    if args.sha256 and not SHA.fullmatch(args.sha256.lower()):
        parser.error("Expected a SHA-256 hex digest")
    if args.output.exists():
        parser.error("Output already exists")

    headers = {"User-Agent": "Wearhyst-screenshot-CI", "Accept": "application/vnd.github+json"}
    endpoint = "tags/" + quote(args.tag, safe="") if args.tag else "latest"
    url = f"https://api.github.com/repos/{REPO}/releases/{endpoint}"
    opener = build_opener(ReleaseRedirect())
    with opener.open(Request(url, headers=headers), timeout=40) as response:
        raw = response.read(MAX_METADATA + 1)
        if len(raw) > MAX_METADATA:
            raise ValueError("Catalogue release metadata exceeds the approved limit")
        metadata = json.loads(raw)
    tag, (revision, name, asset_url, size, api_digest) = choose_asset(metadata, args.tag, args.asset)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as folder:
        artifact = Path(folder) / "catalogue.whc"
        request = Request(asset_url, headers={"User-Agent": headers["User-Agent"]})
        digest = hashlib.sha256()
        length = 0
        with opener.open(request, timeout=45) as response, artifact.open("xb") as file:
            while block := response.read(128 * 1024):
                length += len(block)
                if length > size:
                    raise ValueError("Catalogue download exceeds advertised size")
                file.write(block)
                digest.update(block)
        actual = digest.hexdigest()
        if length != size:
            raise ValueError("Catalogue size does not match release metadata")
        if api_digest and actual != api_digest[7:]:
            raise ValueError("Catalogue digest does not match GitHub metadata")
        if args.sha256 and actual != args.sha256.lower():
            raise ValueError("Catalogue digest does not match the pinned input")

        # Reuse the exact release signature, inventory, hash and archive limits.
        source = Path(__file__).resolve().parent
        spec = importlib.util.spec_from_file_location(
            "wearhyst_catalogue_verifier", source / "prepare-bundled-catalogue.py"
        )
        verifier = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(verifier)
        key = source.parent / "phone/src/main/res/raw/catalogue_key.der"
        if verifier.verify(artifact, key) != revision:
            raise ValueError("Signed catalogue revision differs from its release asset name")
        artifact.replace(args.output)
    print(f"Verified catalogue {tag}/{name}, revision {revision}, SHA-256 {actual}")


if __name__ == "__main__":
    main()
