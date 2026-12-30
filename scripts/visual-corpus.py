#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Prepare and optionally execute a reproducible WFF2–5 host visual corpus from signed WHC.

No generated image is automatically accepted as a golden or labeled as device evidence.
"""
import argparse
import datetime as dt
import hashlib
import importlib.util
import io
import json
import math
from pathlib import Path
import re
import subprocess
import sys
import zipfile

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("catalogue_regression", HERE / "catalogue-regression.py")
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)

DATA = {
    "IS_24_HOUR_MODE":"b:true", "BATTERY_PERCENT":"n:50",
    "HEART_RATE":"n:72", "STEP_COUNT":"n:5000", "STEP_GOAL":"n:10000",
    "WEATHER.IS_AVAILABLE":"b:true", "WEATHER.IS_ERROR":"b:false",
    "WEATHER.TEMPERATURE":"n:18", "WEATHER.CONDITION":"n:0",
    "WEATHER.CONDITION_NAME":"s:Clear", "WEATHER.IS_DAY":"b:true",
    "WEATHER.DAY_TEMPERATURE_LOW":"n:10", "WEATHER.DAY_TEMPERATURE_HIGH":"n:23",
    "WEATHER.TEMPERATURE_UNIT":"n:1",
    "WEATHER.HOURS.3.IS_AVAILABLE":"b:true", "WEATHER.HOURS.3.TEMPERATURE":"n:19",
    "WEATHER.HOURS.3.CONDITION":"n:0", "WEATHER.HOURS.3.CONDITION_NAME":"s:Clear",
    "WEATHER.HOURS.3.IS_DAY":"b:true",
}
UNAVAILABLE = {
    "WEATHER.IS_AVAILABLE":"b:false", "WEATHER.IS_ERROR":"b:true",
    "WEATHER.TEMPERATURE":"n:0", "WEATHER.CONDITION_NAME":"s:Unknown",
    "WEATHER.IS_DAY":"b:false", "WEATHER.HOURS.3.IS_AVAILABLE":"b:false",
    "WEATHER.HOURS.3.TEMPERATURE":"n:0", "WEATHER.HOURS.3.CONDITION_NAME":"s:Unknown",
    "WEATHER.HOURS.3.IS_DAY":"b:false"
}
def write_new(path, data):
    with path.open("x", encoding="utf-8", newline="\n") as f:
        f.write(data)

def new_json(path, payload):
    write_new(path, json.dumps(payload, ensure_ascii=False, indent=2, sort_keys=True)+"\n")

def signed_objects(z, trust, minimum):
    entries=audit.zip_inventory(z,audit.MAX_BUNDLE,audit.MAX_WHC)
    inv=z.read("WHC1"); sig=z.read("signature.der")
    audit.require(len(inv)<=512<<10,"Signed inventory bound exceeded")
    audit.verify_signature(inv,sig,trust)
    lines=inv.decode("utf-8","strict").splitlines()
    audit.require(bool(lines) and inv.endswith(b"\n") and re.fullmatch(r"WHC1 [1-9][0-9]{0,18}",lines[0]),"Malformed signed inventory")
    revision=int(lines[0].split()[1]); audit.require(revision>=minimum,"Catalogue version rollback")
    hashes={}
    for row in lines[1:]:
        digest,path=row.split(" ",1)
        audit.safe_path(path)
        audit.require(audit.HEX.fullmatch(digest) and path not in hashes and path not in ("WHC1","signature.der"),"Invalid inventory entry")
        hashes[path]=digest
    audit.require(list(hashes)==sorted(hashes) and set(entries)==set(hashes)|{"WHC1","signature.der"},"Noncanonical/incomplete inventory")
    for path,digest in hashes.items():
        audit.require(audit.sha(z.read(path))==digest,f"Signed digest mismatch: {path}")
    payload=z.read("index.json")
    audit.require(z.read("index.sha256")==f"{audit.sha(payload)}  index.json\n".encode(),"Index hash mismatch")
    faces=audit.by_id(audit.parse_json(payload)["faces"],"signed faces")
    audit.require(len(faces)<=128 and all(audit.FACE_ID.fullmatch(face) for face in faces),"Invalid face IDs")
    audit.require({f["bundle"]["path"] for f in faces.values()}=={p for p in entries if p.startswith("bundles/")},"Orphan/missing bundle")
    return revision,faces

def profile_row(face,target):
    rows=[r for r in face["compatibility"] if r["wff_version"]==target]
    audit.require(len(rows)==1,f"Missing/duplicate WFF{target} compatibility row")
    row=rows[0]
    audit.require(row.get("api_level")==target+32,"Signed WFF/API mapping mismatch")
    status=row["status"]
    audit.require(status in ("verified_exact","verified_degraded","unsupported","unverified"),"Unknown profile status")
    if status.startswith("verified_"):
        audit.require(isinstance(row.get("output_sha256"),str) and audit.HEX.fullmatch(row["output_sha256"]),"Missing verified output digest")
        if target in (4,5):
            audit.require(status=="verified_exact" and row["output_sha256"]==face["watchface_sha256"],"Native verified profile must be byte-identical")
    return row

def safe_extract(z, ident, face, out, target, compiler=None):
    row=profile_row(face,target)
    audit.require(row["status"].startswith("verified_"),f"{ident}: profile unavailable")
    audit.require(target>=4 or compiler,"WFF2/3 requires the FastWWF profile compiler")
    bundle=face["bundle"]
    audit.require(bundle["path"]==f"bundles/{ident}.zip","Bundle identity mismatch")
    raw=z.read(bundle["path"])
    audit.require(len(raw)==bundle["bytes"] and audit.sha(raw)==bundle["sha256"],"Bundle hash mismatch")
    with zipfile.ZipFile(io.BytesIO(raw)) as b:
        entries=audit.zip_inventory(b,audit.MAX_XML,64<<20)
        audit.require(len(entries)==bundle["entries"] and sum(x.file_size for x in entries.values())==bundle["uncompressed_bytes"],"Bundle inventory mismatch")
        xml=b.read("res/raw/watchface.xml")
        audit.require(audit.sha(xml)==face["watchface_sha256"] and audit.sha(b.read("AndroidManifest.xml"))==face["manifest_sha256"],"Manifest/XML identity mismatch")
        # Signed bytes only. The optional signed reduction profile is FastWWF's input.
        for name in entries:
            if name not in ("AndroidManifest.xml","assets/fastwwf-profile.tsv") and not name.startswith("res/"):
                continue
            dst=out.joinpath(*name.split("/"))
            dst.parent.mkdir(parents=True, exist_ok=True)
            with dst.open("xb") as f:
                f.write(b.read(name))
    if compiler:
        generated=out/"profile-output"
        proc=subprocess.run([*compiler,str(out),str(target),row["status"],face["watchface_sha256"],row["output_sha256"],str(generated)],
                            capture_output=True,text=True,timeout=180)
        audit.require(proc.returncode==0,f"{ident}: FastWWF rejected signed WFF{target} reproduction: {proc.stderr[:1500]}")
        compiled=(generated/"watchface.xml").read_bytes()
        audit.require(audit.sha(compiled)==row["output_sha256"],"Computed XML digest differs from signed output")
        manifest=(generated/"AndroidManifest.xml").read_bytes()
        ns="{http://schemas.android.com/apk/res/android}"
        tree=audit.parse_xml(manifest);sdk=tree.find("uses-sdk")
        marker=[p for p in tree.findall("./application/property") if p.get(ns+"name")=="com.google.wear.watchface.format.version"]
        audit.require(sdk is not None and sdk.get(ns+"minSdkVersion")==str(target+32) and sdk.get(ns+"targetSdkVersion")==str(target+32)
                      and len(marker)==1 and marker[0].get(ns+"value")==str(target),"Generated manifest does not match requested target")
        (generated/"watchface.xml").replace(out/"res/raw/watchface.xml")
        (generated/"AndroidManifest.xml").replace(out/"AndroidManifest.xml")
        generated.rmdir()
    else:
        compiled=xml
        audit.require(audit.sha(compiled)==row["output_sha256"],"Native profile hash mismatch")
    return audit.parse_xml(compiled)

def plan_cases(ident, xml, target, viewport):
    defaults={}
    options={}
    definitions=[conf for conf in xml.findall("./UserConfigurations/*") if conf.tag!="Flavors"]
    for conf in definitions:
        key=conf.attrib["id"]; default=conf.attrib["defaultValue"]
        audit.require(re.fullmatch(r"[A-Za-z0-9_.-]{1,80}",key) and key not in defaults,"Unsafe config ID")
        defaults[key]=default
        options[key]=["TRUE","FALSE"] if conf.tag=="BooleanConfiguration" else [
            x.get("id") for x in conf if x.get("id") is not None]
    slots=audit.scene_slots(xml)
    flavors,policies=audit.parse_flavors(xml,{c.attrib["id"]:c for c in definitions},slots)
    by_preset={f["id"]:f["configurations"] for f in flavors["options"]} if flavors else {}
    default_flavor=flavors["default"] if flavors else None
    default_choices=defaults|by_preset.get(default_flavor,{})
    preview=next((m.get("value") for m in xml.findall("Metadata") if m.get("key")=="PREVIEW_TIME"),None)
    sources=set(re.findall(r"\[([A-Z][A-Z0-9_.]+)\]",audit.ET.tostring(xml,encoding="unicode")))
    slot_defaults={}
    for slot in slots:
        ident_slot=slot.get("slotId","")
        audit.require(re.fullmatch(r"[A-Za-z0-9_.-]{1,60}",ident_slot),"Unsafe complication slot ID")
        default=slot.find("DefaultProviderPolicy")
        if default is not None:
            slot_defaults[ident_slot]=default.attrib
    cases={}
    def add(label,time,mode="ACTIVE",surface="LIVE",date="2026-12-28",override=None,unavailable=False,flavor=None):
        instant=dt.datetime.combine(dt.date.fromisoformat(date),dt.time.fromisoformat(time),dt.timezone.utc).isoformat().replace("+00:00","Z")
        fields={"face":ident,"instant":instant,"zone":"UTC","mode":mode,"surface":surface,
                "target_wff":str(target),"viewport":f"{viewport}x{viewport}"}
        flavor=flavor or default_flavor
        if flavor is not None:
            fields["flavor"]=flavor
        fields.update({"cfg."+key:value for key,value in (defaults|by_preset.get(flavor,{})|(override or {})).items()})
        values=DATA|(UNAVAILABLE if unavailable else {})
        fields.update({"data."+key:value for key,value in values.items() if key in sources or key=="IS_24_HOUR_MODE"})
        effective_policies=slot_defaults|policies.get(flavor,{})
        # Only explicit EMPTY policies are fully modelled. Non-empty providers need real inputs.
        for slot_id,policy in effective_policies.items():
            if policy.get("defaultSystemProviderType")=="EMPTY" and not (
                policy.get("primaryProvider") or policy.get("secondaryProvider")
            ):
                fields["data.slot."+slot_id+".type"]="s:EMPTY"
        audit.require(all(isinstance(v,str) and "\n" not in v and "\r" not in v for v in fields.values()),"Unsafe fixture value")
        audit.require(label not in cases,"Duplicate case")
        cases[label]=fields
    if preview:
        add("preview-time",preview,surface="PICKER_PREVIEW")
        add("same-time-live",preview)
        add("same-time-aod",preview,"AOD")
    else:
        add("live-default","10:08:32")
        add("aod-default","10:08:32","AOD")
    add("year-rollover","23:59:59.900",date="2026-12-31",unavailable=True)
    add("midnight-aod","00:00:00","AOD",date="2027-01-01",unavailable=True)
    for key, choices in options.items():
        # One alternate per palette-like native configuration, not a claim of full combinations.
        if key not in ("palette","phosphor","field_color","paper","pigment"):continue
        alternate=next((x for x in choices if x!=default_choices[key]),None)
        if alternate is not None:
            add("alternate-"+key,"16:33:00",override={key:alternate})
            add("alternate-"+key+"-aod","16:33:00","AOD",override={key:alternate})
    for i,preset in enumerate(by_preset):
        if preset==default_flavor:
            continue
        add(f"flavor-{i:02d}","16:33:00",flavor=preset)
        add(f"flavor-{i:02d}-aod","16:33:00","AOD",flavor=preset)
    if ident=="turnpoint":
        add("ready-watch-report","20:11:01")
        add("ready-watch-report-aod","20:11:01","AOD")
        add("route-watch-report","09:49:00")
        add("route-watch-report-aod","09:49:00","AOD")
        add("arrived-home","10:15:00")
        add("arrived-home-aod","10:15:00","AOD")
    if ident=="loupe":
        add("historical-loupe","16:33:00")
        add("historical-loupe-aod","16:33:00","AOD")
        add("historical-loupe-late-second","16:33:59.900")
    return cases

def prepare(whc,key,out,target,viewport,minimum,only,compiler=None):
    audit.require(whc.is_file() and not whc.is_symlink() and whc.stat().st_size<=audit.MAX_WHC,"Missing/unsafe WHC")
    audit.require(not out.exists() and not out.is_symlink(),"Output directory already exists")
    with zipfile.ZipFile(whc) as z:
        revision,faces=signed_objects(z,key,minimum)
        audit.require(not only or set(only)<=set(faces),"Unknown requested face")
        out.mkdir()
        with whc.open("rb") as stream:
            digest=hashlib.file_digest(stream,"sha256").hexdigest()
        summary={"revision":revision,"target_wff":target,"viewport":viewport,
                 "whc_sha256":digest,
                 "scope":"HOST_RENDER_ONLY_NOT_DEVICE_OR_GOLDEN","faces":{}}
        total=sum(f["bundle"]["uncompressed_bytes"] for ident,f in faces.items() if not only or ident in only)
        audit.require(total<=512<<20,"Corpus extraction budget")
        for ident,face in sorted(faces.items()):
            if only and ident not in only:continue
            row=profile_row(face,target)
            binding={"bundle_sha256":face["bundle"]["sha256"],"authored_xml_sha256":face["watchface_sha256"],
                     "target_wff":target,"profile_status":row["status"],"reason":row.get("reason"),
                     "lowered_xml_sha256":row.get("output_sha256"),"case_count":0,"cases":[]}
            summary["faces"][ident]=binding
            if not row["status"].startswith("verified_"):
                binding["availability"]="UNAVAILABLE"
                continue
            bundle=out/"bundles"/ident
            xml=safe_extract(z,ident,face,bundle,target,compiler)
            binding["availability"]="AVAILABLE"
            binding["render_manifest_sha256"]=audit.sha((bundle/"AndroidManifest.xml").read_bytes())
            cases=plan_cases(ident,xml,target,viewport)
            dest=out/"cases"/ident
            dest.mkdir(parents=True)
            for label,fields in cases.items():
                write_new(dest/(label+".properties"),"".join(f"{k}={v}\n" for k,v in fields.items()))
            binding.update({"case_count":len(cases),"cases":list(cases)})
        new_json(out/"plan.json",summary)
        return summary

def turnpoint_oracle(image, label, case):
    """Independent default-glacier needle geometry from checked-in Turnpoint contract.

    The route needle is outlined (black center): sample both sides of its axis,
    not just one center pixel. This checks presence and position, not OEM fidelity.
    """
    if label not in {"ready-watch-report","ready-watch-report-aod","route-watch-report","route-watch-report-aod"}:
        return None
    expected_facts={"cfg.palette":"glacier","cfg.start_hour":"hour9","cfg.start_minute_tens":"startt20",
                    "cfg.start_minute_ones":"startu9","cfg.duration_base":"durbase40","cfg.duration_add":"duradd6",
                    "cfg.turn_base":"turnbase0","cfg.turn_add":"turnadd0","viewport":"480x480"}
    props=dict(line.split("=",1) for line in case.read_text().splitlines() if line and not line.startswith("#"))
    if any(props.get(k)!=v for k,v in expected_facts.items()):
        return {"status":"INCOMPLETE","reason":"Needle oracle requires exact default glacier geometry and 480px viewport"}
    try:
        from PIL import Image
    except ImportError:
        return {"status":"INCOMPLETE","reason":"Pillow not installed"}
    try:
        with Image.open(image) as src:
            if src.size != (480,480):return {"status":"INCOMPLETE","reason":"Viewport mismatch"}
            im=src.convert("RGB")
            active=not label.endswith("-aod")
            route="route-watch" in label
            current=(182,231,255) if active else (159,194,232)
            planned=(182,179,255) if active else (164,168,237)
            def matches(angle,color):
                theta=math.radians(angle)
                count=0
                for radius in (75,85,95,105,115):
                    hits=0
                    for side in range(-9,10):
                        x=round(240+radius*math.sin(theta)+side*math.cos(theta))
                        y=round(240-radius*math.cos(theta)+side*math.sin(theta))
                        rgb=im.getpixel((x,y))
                        if max(abs(a-b) for a,b in zip(rgb,color))<=30:hits+=1
                    if hits>=2:count+=1
                return count
            current_count=matches(-60 if route else 0,current)
            plan_count=matches(60,planned)
            valid=current_count>=4 and (plan_count>=4 if route else plan_count<=1)
            return {"status":"HOST_PASS" if valid else "FAIL","current_sections":current_count,
                    "route_sections":plan_count,"route_expected":route,"sections_total":5,
                    "reason":"Pixel presence at contract-defined needle axes"}
    except (OSError,ValueError):
        return {"status":"INCOMPLETE","reason":"Invalid rendered PNG"}

def run(out,summary,command,timeout):
    results={}
    for face,record in summary["faces"].items():
        if record.get("availability")=="UNAVAILABLE":
            results[face]={"case_count":0,"case_status":{},"profile_status":record["profile_status"],"reason":record["reason"],
                           "status":"UNAVAILABLE","exit_code":None}
            continue
        dst=out/"rendered"/face
        dst.parent.mkdir(parents=True,exist_ok=True)
        report=out/"rendered"/(face+".json")
        try:
            process=subprocess.run([*command,"render-batch",str(out/"bundles"/face),"--cases",str(out/"cases"/face),"--out-dir",str(dst),"--report",str(report)],
                                   capture_output=True,text=True,timeout=timeout)
            status=process.returncode
            write_new(out/"rendered"/(face+".log"),(process.stdout+"\n"+process.stderr)[:1<<20])
        except subprocess.TimeoutExpired:
            status=2
        # An exit code alone must not confer a pass when there is missing output/report.
        case_status = {}
        independent_checks = {}
        for label in record["cases"]:
            try:
                details = audit.parse_json((dst/(label+".json")).read_bytes())
                state = details["status"]
                if state not in {"HOST_PASS","FAIL","INCOMPLETE"}:
                    state = "INCOMPLETE"
                if state == "HOST_PASS" and not all((dst/(label+ext)).is_file() for ext in (".properties",".png")):
                    state = "INCOMPLETE"
            except (OSError,ValueError,KeyError):
                state = "INCOMPLETE"
            if face=="turnpoint" and state=="HOST_PASS" and not record.get("customized_oracle_disabled"):
                check=turnpoint_oracle(dst/(label+".png"),label,out/"cases"/face/(label+".properties"))
                if check is not None:
                    independent_checks[label]=check
                    if check["status"]!="HOST_PASS":state=check["status"]
            case_status[label] = state
        if status==0 and (not report.is_file() or any(s!="HOST_PASS" for s in case_status.values())):
            status=1 if "FAIL" in case_status.values() else 2
        elif "FAIL" in case_status.values():
            status=1
        results[face]={"apk_sha256":record.get("apk_sha256"),"customized_xml_sha256":record.get("customized_xml_sha256"),"profile_status":record.get("profile_status"),"lowered_xml_sha256":record.get("lowered_xml_sha256"),"target_wff":record.get("target_wff"),"case_count":len(record["cases"]),"case_status":case_status,"independent_checks":independent_checks,"exit_code":status,
                       "status":"FAIL" if status==1 else "HOST_PASS" if status==0 else "INCOMPLETE"}
    new_json(out/"results.json",{"scope":summary.get("scope","HOST_RENDER_ONLY_NOT_DEVICE_OR_GOLDEN"),"target_wff":summary.get("target_wff"),"faces":results})
    return 1 if any(r["exit_code"]==1 for r in results.values()) else 2 if any(r["exit_code"] not in (None,0) for r in results.values()) or not any(r["exit_code"] is not None for r in results.values()) else 0

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("whc",type=Path);p.add_argument("--key",type=Path,required=True)
    p.add_argument("--out",type=Path,required=True);p.add_argument("--target",type=int,choices=[2,3,4,5],default=4)
    p.add_argument("--profile-classpath",help="FastWWF visual-profile compiler JAR and Kotlin stdlib; required for WFF2/3")
    p.add_argument("--viewport",type=int,default=480);p.add_argument("--min-revision",type=int,default=8)
    p.add_argument("--face",action="append")
    group=p.add_mutually_exclusive_group()
    group.add_argument("--verity",type=Path,help="path to existing CLI wrapper")
    group.add_argument("--classpath",help="precompiled Verity and Kotlin stdlib JVM classpath (avoids redundant compilation)")
    p.add_argument("--timeout",type=int,default=600,help="per face batch seconds")
    a=p.parse_args()
    if not 32<=a.viewport<=1024 or not 1<=a.min_revision or not 1<=a.timeout<=1800:p.error("Invalid bounded option")
    try:
        if a.target<4 and not a.profile_classpath:p.error("WFF2/3 requires --profile-classpath")
        compiler=["java","-Djava.awt.headless=true","-Xmx1g","-cp",a.profile_classpath,"VisualProfileKt"] if a.profile_classpath else None
        summary=prepare(a.whc,a.key,a.out.resolve(),a.target,a.viewport,a.min_revision,a.face,compiler)
        print(f"Authenticated revision {summary['revision']}, {len(summary['faces'])} faces, {sum(len(x['cases']) for x in summary['faces'].values())} explicit cases.")
        command=([str(a.verity.resolve())] if a.verity else
                 ["java","-Djava.awt.headless=true","-Xmx2g","-cp",a.classpath,"studio.sysrv.verity.MainKt"] if a.classpath else None)
        return run(a.out.resolve(),summary,command,a.timeout) if command else 0
    except (OSError,ValueError,KeyError,subprocess.TimeoutExpired,zipfile.BadZipFile) as e:
        print(f"Visual corpus rejected: {e}",file=sys.stderr);return 1
if __name__=="__main__":
    sys.exit(main())
