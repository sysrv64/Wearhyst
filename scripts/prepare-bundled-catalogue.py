#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Verify externally signed WHC data and stage it as build-only APK assets."""
import argparse,hashlib,re,shutil,subprocess,tempfile,zipfile,os
from pathlib import Path
MAX_ARCHIVE=192*1024*1024
MAX_ENTRY=32*1024*1024
MAX_TOTAL=256*1024*1024
def verify(source:Path,key:Path)->int:
    if not source.is_file() or not 128<=source.stat().st_size<=MAX_ARCHIVE:
        raise ValueError("Catalogue file missing or exceeds the approved WHC size")
    with zipfile.ZipFile(source) as z, tempfile.TemporaryDirectory() as td:
        entries=z.infolist()
        if not 4<=len(entries)<=4096 or len({e.filename for e in entries})!=len(entries):
            raise ValueError("Invalid inventory size or duplicate names")
        if sum(e.file_size for e in entries)>MAX_TOTAL or any(not 0<e.file_size<=MAX_ENTRY for e in entries):
            raise ValueError("Catalogue expanded size exceeds limits")
        if z.getinfo("WHC1").file_size>512*1024 or z.getinfo("signature.der").file_size>128:
            raise ValueError("Bad manifest or signature size")
        data=z.read("WHC1")
        sig=Path(td)/"signature.der";sig.write_bytes(z.read("signature.der"))
        subprocess.run(["openssl","dgst","-sha256","-verify",str(key),"-keyform","DER","-signature",str(sig)],input=data,check=True)
        lines=data.decode("utf-8").splitlines()
        if not lines or not re.fullmatch(r"WHC1 [1-9][0-9]*",lines[0]):
            raise ValueError("Invalid catalogue revision")
        revision=int(lines[0].split(" ")[1])
        hashes={}
        for line in lines[1:]:
            if not re.fullmatch(r"[a-f0-9]{64} [A-Za-z0-9_./-]{1,240}",line):
                raise ValueError("Invalid manifest record")
            digest,path=line.split(" ",1)
            if path in hashes or ".." in path or path.startswith("/") or path in {"WHC1","signature.der"}:
                raise ValueError("Unsafe catalogue path")
            hashes[path]=digest
        if set(hashes)|{"WHC1","signature.der"}!=set(z.namelist()):
            raise ValueError("Catalogue inventory mismatch")
        for path,expected in hashes.items():
            with z.open(path) as stream:
                if hashlib.file_digest(stream,"sha256").hexdigest()!=expected:
                    raise ValueError("Catalogue hash mismatch: "+path)
        return revision
def prepare_output(out: Path) -> None:
    """Refuse unexpected output contents instead of deleting unrelated files."""
    if out.is_symlink():
        raise ValueError("Refusing a symlink as the generated asset directory")
    out.mkdir(parents=True, exist_ok=True)
    expected = {"catalogue.whc", "catalogue-revision.txt"}
    if any(file.name not in expected for file in out.iterdir()):
        raise ValueError("Unexpected file in generated catalogue asset directory")


def stage_empty(out: Path) -> None:
    """Stage no bundled catalogue; never retain bytes from an older build."""
    prepare_output(out)
    for name in ("catalogue.whc", "catalogue-revision.txt"):
        (out / name).unlink(missing_ok=True)
    print("No bundled catalogue requested; staged an online-only manager")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("source", type=Path, nargs="?")
    p.add_argument("key", type=Path, nargs="?")
    p.add_argument("out", type=Path, nargs="?")
    p.add_argument("--empty", type=Path, help="Stage an empty generated asset directory")
    p.add_argument("--minimum-revision", type=int, default=9)
    a = p.parse_args()
    if a.empty is not None:
        if any(v is not None for v in (a.source, a.key, a.out)):
            p.error("--empty cannot be combined with an explicit signed catalogue")
        stage_empty(a.empty)
        return
    if None in (a.source, a.key, a.out):
        p.error("Provide source, trusted public key and output directory, or --empty")
    if not a.source.is_file():
        p.error("The explicitly selected WHC does not exist")
    prepare_output(a.out)
    # Copy to an isolated temp file before verifying, so no source mutation between validation and staging.
    with tempfile.TemporaryDirectory(dir=a.out) as td:
        temp=Path(td)/"catalogue.whc";shutil.copyfile(a.source,temp)
        rev=verify(temp,a.key)
        if rev<a.minimum_revision:raise ValueError(f"Catalogue revision {rev} is older than required {a.minimum_revision}")
        revfile=Path(td)/"catalogue-revision.txt";revfile.write_text(str(rev)+"\n")
        os.replace(temp,a.out/"catalogue.whc")
        os.replace(revfile,a.out/"catalogue-revision.txt")
    print(f"Verified and staged catalogue revision {rev}")
if __name__=="__main__":main()
