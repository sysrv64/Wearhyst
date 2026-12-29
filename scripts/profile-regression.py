#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Bind all available FastWWF XML profile outputs to current source and verified report.
The resulting TSV is consumed by Verity matrix. No generated output can be
silently omitted, replaced, or relabelled as verified.
"""
from pathlib import Path
import argparse,importlib.util
S=importlib.util.spec_from_file_location("catalogue_regression",Path(__file__).with_name("catalogue-regression.py"))
M=importlib.util.module_from_spec(S);S.loader.exec_module(M)
def gate(catalogue:Path,profiles:Path):
 source=catalogue/"Wear-Collection-Source"
 source_faces=M.by_id(M.parse_json(M.local(source,"catalog.json"))["faces"],"catalogue")
 verified=M.by_id(M.parse_json(M.local(catalogue,"publisher/compatibility.json"))["faces"],"compatibility")
 matrix=M.parse_json(M.local(profiles,"lowering.json"))
 M.require(isinstance(matrix,list),"Matrix report must be an array")
 expected={(id,w) for id in source_faces for w in M.VERSIONS}
 actual={(r["id"],r["wff_version"]) for r in matrix}
 M.require(len(matrix)==len(actual)==len(expected) and actual==expected and set(source_faces)==set(verified),"Missing/duplicate matrix outputs")
 tsv=[]
 checked=0; unavailable=0
 for row in sorted(matrix,key=lambda r:(r["id"],r["wff_version"])):
  ident=row["id"];v=row["wff_version"]
  direction=Path(source_faces[ident]["metadata"]).parent.as_posix()
  M.require(row["face"]==direction,"Matrix source directory identity mismatch")
  raw=M.local(source,f"{direction}/res/raw/watchface.xml");sha=M.sha(raw)
  M.require(row["source_sha256"]==verified[ident]["source_sha256"]==sha,"Matrix inputs stale")
  recs=[r for r in verified[ident]["versions"] if r["wff_version"]==v]
  M.require(len(recs)==1,"Missing/duplicate verified profile row")
  rec=recs[0]
  M.require(rec["api_level"]==row["api_level"]==M.VERSIONS[v],"WFF/API mismatch")
  if not row["lowered"]:
   M.require(rec["status"]=="unsupported" and row["output_sha256"] is None,"Unlowered XML advertised as available")
   unavailable+=1;continue
  output=profiles/f"{direction}/v{v}.xml"
  if output.is_file() and not output.is_symlink() and output.stat().st_size>M.MAX_XML:
   M.require(v in (2,3) and rec["status"]=="unsupported" and any(d.get("code")=="VERITY_XML_LIMIT" for d in rec.get("diagnostics",[])) and output.resolve().is_relative_to(profiles.resolve()),"Oversized lowered profile must be explicitly unsupported")
   import hashlib
   with output.open("rb") as f:M.require(hashlib.file_digest(f,"sha256").hexdigest()==row["output_sha256"],"Oversized lowered XML bytes differ from report")
   unavailable+=1;continue
  data=M.local(profiles,f"{direction}/v{v}.xml")
  digest=M.sha(data)
  M.require(digest==row["output_sha256"],"Lowered XML bytes differ from report")
  M.verify_structure(M.parse_xml(data))
  if v in (4,5):M.require(digest==sha and row["exact"],"Native profile is not byte-identical to authored XML")
  checked+=1
  if not rec["status"].startswith("verified_"):
   M.require(rec["status"] in ("unsupported","unverified"),"Unrecognized unavailable profile")
   unavailable+=1;continue
  M.require(rec["output_sha256"]==digest,"Available compiled XML hash differs from published report")
  M.require((rec["status"]=="verified_exact")==row["exact"],"Exact/degraded profile label mismatch")
  tsv.append(f"{ident}\t{direction}\t{v}\t{digest}\t{rec['status']}")
 print(f"Checked {len(matrix)} source-bound profile rows, {checked} actual lowered XMLs, {len(tsv)} available, {unavailable} explicitly unavailable.")
 return "\n".join(tsv)+"\n"
def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument("catalogue",type=Path);p.add_argument("profiles",type=Path);p.add_argument("--out",required=True,type=Path);a=p.parse_args()
 output=gate(a.catalogue,a.profiles)
 with a.out.open("x") as f:f.write(output)
if __name__=="__main__":main()
