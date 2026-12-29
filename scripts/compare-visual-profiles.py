#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Compare host-only exact FastWWF profiles with explicit matching semantic facts.

This is not an OEM comparison or an automatic golden. Never compares degraded,
unavailable or incomplete frames, or claims equivalence of unmatched cases.
"""
import argparse, json, hashlib, datetime
from pathlib import Path
from PIL import Image

def load(path):
    return json.loads(path.read_text())
def props(path):
    result={}
    for line in path.read_text().splitlines():
        if line and not line.startswith("#"):
            k,v=line.split("=",1)
            if k in result: raise ValueError("Duplicate fixture property")
            result[k]=v
    return result
def pixels(path):
    with Image.open(path) as im:
        if im.width!=im.height or not 32<=im.width<=1024:
            raise ValueError("Invalid host viewport")
        return im.size,hashlib.sha256(im.convert("RGBA").tobytes()).hexdigest()
def evidence(root,ident,case,expected):
    at=root/"rendered"/ident
    report=load(at/(case+".json"))
    meta=props(at/(case+".properties"))
    if report["status"]!="HOST_PASS" or meta.get("evidence")!="HOST_RENDER" or meta.get("origin")!="Verity-0.3":
        return False
    for k,v in expected.items():
        if k=="instant":
            if datetime.datetime.fromisoformat(meta[k])!=datetime.datetime.fromisoformat(v):return False
        elif meta.get("param."+k if k.startswith(("data.","cfg.")) else k)!=v:return False
    return True
def check_pair(a,b):
    ap,bp=load(a/"plan.json"),load(b/"plan.json")
    ar,br=load(a/"results.json"),load(b/"results.json")
    if ap["whc_sha256"]!=bp["whc_sha256"] or ap["target_wff"]==bp["target_wff"] or ap["viewport"]!=bp["viewport"]:
        raise ValueError("Different catalogue or same target or viewport mismatch")
    if ap["target_wff"]!=ar["target_wff"] or bp["target_wff"]!=br["target_wff"]:
        raise ValueError("Plan/result targets differ")
    results={}
    for ident,face in ap["faces"].items():
        other=bp["faces"].get(ident)
        if other is None or face["authored_xml_sha256"]!=other["authored_xml_sha256"] or face["bundle_sha256"]!=other["bundle_sha256"]:
            raise ValueError(f"Mismatched signed source: {ident}")
        if face["profile_status"]!="verified_exact" or other["profile_status"]!="verified_exact":
            results[ident]={"status":"NOT_EXACT_COMPARABLE","cases":{}};continue
        if hashlib.sha256((a/"bundles"/ident/"res/raw/watchface.xml").read_bytes()).hexdigest()!=face["lowered_xml_sha256"] or hashlib.sha256((b/"bundles"/ident/"res/raw/watchface.xml").read_bytes()).hexdigest()!=other["lowered_xml_sha256"]:
            raise ValueError("Actual lowered XML changed after corpus")
        cases={}
        for case in sorted(set(face["cases"])|set(other["cases"])):
            left=ar["faces"][ident]["case_status"].get(case)
            right=br["faces"][ident]["case_status"].get(case)
            if left!="HOST_PASS" or right!="HOST_PASS":
                cases[case]="INCOMPLETE";continue
            p=props(a/"cases"/ident/(case+".properties"))
            q=props(b/"cases"/ident/(case+".properties"))
            if not evidence(a,ident,case,p) or not evidence(b,ident,case,q):
                cases[case]="INCOMPLETE";continue
            if p.pop("target_wff")!=str(ap["target_wff"]) or q.pop("target_wff")!=str(bp["target_wff"]):
                raise ValueError("Case relabelled")
            # All remaining visual facts must agree; don't normalize away lowerings.
            if p!=q:
                cases[case]="UNMATCHED_FIXTURE";continue
            pa=pixels(a/"rendered"/ident/(case+".png"))
            pb=pixels(b/"rendered"/ident/(case+".png"))
            cases[case]="HOST_PIXEL_IDENTICAL" if pa==pb else "HOST_PIXEL_DIFFERENCE"
        results[ident]={"status":"CHECKED","cases":cases}
    return {"reference":ap["target_wff"],"candidate":bp["target_wff"],"whc_sha256":ap["whc_sha256"],
            "scope":"HOST_EXACT_PROFILE_COMPARISON_ONLY","faces":results}
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("reference",type=Path);p.add_argument("candidate",type=Path)
    p.add_argument("--out",type=Path,required=True);a=p.parse_args()
    report=check_pair(a.reference,a.candidate)
    with a.out.open("x") as f:json.dump(report,f,indent=2,sort_keys=True);f.write("\n")
    cases=[state for face in report["faces"].values() for state in face["cases"].values()]
    print({s:cases.count(s) for s in sorted(set(cases))})
    return 1 if "HOST_PIXEL_DIFFERENCE" in cases else 2 if not cases or any(x!="HOST_PIXEL_IDENTICAL" for x in cases) else 0
if __name__=="__main__":raise SystemExit(main())
