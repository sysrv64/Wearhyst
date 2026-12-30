#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Independent source/WHC consistency gate. Never runs authoring code or signs anything.

This verifies current editable inputs and optionally an existing signed release against
them. Source-only success is not a claim that assets, APKs or device rendering passed.
"""
from __future__ import annotations
import argparse
import collections
import base64
import unicodedata
import hashlib
import io
import json
import re
import stat
import subprocess
import tempfile
import zipfile
from pathlib import Path
import xml.etree.ElementTree as ET

HEX = re.compile(r"[0-9a-f]{64}\Z")
FACE_ID = re.compile(r"[a-z0-9]+(?:-[a-z0-9]+)*\Z")
PATH = re.compile(r"[A-Za-z0-9_.@() +\-/]{1,320}\Z")
ANDROID = "{http://schemas.android.com/apk/res/android}"
STATUSES = {"verified_exact", "verified_degraded", "unsupported", "unverified"}
VERSIONS = {2: 34, 3: 35, 4: 36, 5: 37}
MAX_XML = 16 << 20
MAX_JSON = 4 << 20
MAX_WHC = 192 << 20
MAX_BUNDLE = 32 << 20


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique(pairs):
    d = {}
    for k, v in pairs:
        require(k not in d, f"Duplicate JSON field {k!r}")
        d[k] = v
    return d


def parse_json(data: bytes):
    require(len(data) <= MAX_JSON, "JSON exceeds size bound")
    return json.loads(data.decode("utf-8", "strict"), object_pairs_hook=unique,
                      parse_constant=lambda x: (_ for _ in ()).throw(ValueError(f"Nonfinite number {x}")))


def parse_xml(data: bytes):
    require(0 < len(data) <= MAX_XML, "XML exceeds size bound")
    # Source WFF is always UTF-8. Deny DTD/entities before ElementTree sees them.
    text = data.decode("utf-8", "strict")
    require(not re.search(r"<!\s*(?:DOCTYPE|ENTITY)\b", text, re.I), "DTD/entity declarations are forbidden")
    require("\0" not in text, "NUL in XML")
    return ET.fromstring(text)


def sha(data: bytes):
    return hashlib.sha256(data).hexdigest()


def safe_path(path):
    require(isinstance(path, str) and PATH.fullmatch(path), f"Unsafe path {path!r}")
    require(all(x not in ("", ".", "..") for x in path.split("/")), f"Unsafe path {path!r}")
    return path


def local(root, path, limit=MAX_XML):
    safe_path(path)
    file = root.joinpath(*path.split("/"))
    cursor = root
    for part in path.split("/"):
        cursor = cursor / part
        require(not cursor.is_symlink(), f"Symlink forbidden: {path}")
    require(file.is_file() and file.stat().st_size <= limit, f"Missing/oversized file: {path}")
    data = file.read_bytes()
    require(len(data) <= limit, f"File exceeds bound: {path}")
    return data


def by_id(items, label, key="id"):
    require(isinstance(items, list) and 1 <= len(items) <= 4096, f"{label}: empty/oversized list")
    d = {}
    for item in items:
        ident = item[key]
        require(isinstance(ident, str) and ident and ident not in d, f"{label}: duplicate/invalid {key}: {ident!r}")
        d[ident] = item
    return d


def read_manifest(data):
    r=parse_xml(data)
    require(r.tag=="manifest", "Manifest root is not manifest")
    app=r.findall("application")
    require(len(app)==1 and app[0].get(ANDROID+"hasCode")=="false", "Resource-only android:hasCode=false required")
    require(not any(e.tag in {"activity","activity-alias","service","receiver","provider"} for e in app[0]),
            "Executable Android component forbidden")
    require(any(e.get(ANDROID+"name")=="android.hardware.type.watch" and e.get(ANDROID+"required","true")=="true" for e in r.findall("uses-feature")), "Watch hardware requirement absent")
    p=[e for e in app[0].findall("property") if e.get(ANDROID+"name")=="com.google.wear.watchface.format.version"]
    sdk=r.findall("uses-sdk")
    require(len(p)==len(sdk)==1, "Expected one WFF property and uses-sdk")
    wff=int(p[0].get(ANDROID+"value"))
    min_sdk=int(sdk[0].get(ANDROID+"minSdkVersion"))
    target_sdk=int(sdk[0].get(ANDROID+"targetSdkVersion"))
    require(wff in VERSIONS and min_sdk==VERSIONS[wff] and target_sdk>=min_sdk, "Incompatible manifest WFF/API profile")
    version=int(r.get(ANDROID+"versionCode"))
    name=r.get(ANDROID+"versionName")
    package=r.get("package")
    require(version>=1 and isinstance(name,str) and name, "Invalid APK version")
    require(isinstance(package,str) and re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+",package), "Invalid package")
    return {"package_id":package,"declared_wff":wff,"min_sdk":min_sdk,"target_sdk":target_sdk,"version_code":version,"version_name":name}


def verify_structure(root):
    require(root.tag=="WatchFace" and len(root.findall("Scene"))==1, "Expected single WatchFace Scene")
    count=0
    for cond in root.iter("Condition"):
        children=list(cond)
        expr=cond.findall("Expressions")
        require(len(expr)==1 and children[0] is expr[0] and len(expr[0])>0, "Condition must begin with one nonempty Expressions")
        names=[x.get("name") for x in expr[0]]
        require(all(x.tag=="Expression" and x.get("name") and (x.text or "").strip() for x in expr[0]) and len(set(names))==len(names), "Invalid local expressions")
        branches=children[1:]
        require(branches and branches[0].tag=="Compare" and all(x.tag in ("Compare","Default") for x in branches), "Condition lacks ordered Compare branches")
        require(sum(x.tag=="Default" for x in branches)<=1 and all(x.tag!="Default" for x in branches[:-1]), "Default must be unique and last")
        for branch in branches:
            require(len(branch)==1, f"{branch.tag} contains {len(branch)} scene children; expected exactly one")
            require(branch.tag!="Compare" or branch.get("expression") in names, "Undefined Compare expression")
            count+=1
    for parent in root.iter():
        for e in parent:
            if e.tag in {"Compare","Default","Expressions"}:
                require(parent.tag=="Condition", f"Orphan {e.tag}")
            if e.tag=="Expression": require(parent.tag=="Expressions","Orphan Expression")
    return count


def scene_slots(root):
    return [slot for scene in root.findall("Scene") for slot in scene.iter("ComplicationSlot")]


def parse_flavors(root, xml_cfg, slots):
    """Return canonical editor metadata and preset-specific provider policies."""
    containers=root.findall("./UserConfigurations/Flavors")
    if not containers:
        return None,{}
    require(len(containers)==1,"Expected one Flavors declaration")
    container=containers[0]
    require(1<=len(container)<=20 and all(f.tag=="Flavor" for f in container),
            "Invalid Flavors declarations")
    choices={}
    for ident,cfg in xml_cfg.items():
        choices[ident]=({"TRUE","FALSE"} if cfg.tag=="BooleanConfiguration" else
                        {o.get("id") for o in cfg if o.tag in ("ListOption","ColorOption")})
    actual_slots={e.get("slotId"):e for e in slots}
    require(len(actual_slots)==len(slots),"Ambiguous Flavor scene slot")
    result=[]
    policies={}
    for entry in container:
        ident=entry.get("id")
        label=entry.get("displayName")
        require(ident and label and ident not in policies and 1<=len(entry)<=100,
                "Invalid or duplicate Flavor ID/label")
        settings={}
        seen_slots=set()
        slot_policies={}
        for bind in entry:
            if bind.tag=="Configuration":
                key=bind.get("id")
                option=bind.get("optionId")
                require(key in choices and key not in settings and option and option in choices[key] and len(bind)==0,
                        "Unknown or duplicate Flavor configuration/option")
                settings[key]=option
            elif bind.tag=="ComplicationSlot":
                slot_id=bind.get("slotId")
                require(slot_id in actual_slots and slot_id not in seen_slots and
                        len(bind)<=1 and all(e.tag=="DefaultProviderPolicy" for e in bind),
                        "Invalid Flavor scene slot reference")
                seen_slots.add(slot_id)
                if len(bind):
                    policy=bind[0]
                    supported=set(actual_slots[slot_id].get("supportedTypes","").split())|{"EMPTY"}
                    require(len(policy)==0 and policy.get("defaultSystemProvider") and
                            policy.get("defaultSystemProviderType") in supported and
                            all(not policy.get(k) or policy.get(k) in supported
                                for k in ("primaryProviderType","secondaryProviderType")),
                            "Invalid Flavor provider policy")
                    slot_policies[slot_id]=policy.attrib
            else:
                raise ValueError("Unexpected Flavor child")
        require(bool(settings),"Flavor must select a configuration")
        result.append({"id":ident,"label":label,"configurations":settings})
        policies[ident]=slot_policies
    default=container.get("defaultValue")
    require(default in policies,"Unknown default Flavor")
    return {"default":default,"options":result},policies


def verify_editor(root, metadata, editor, complications, string_labels=None):
    declared=metadata["editor"]
    require(declared.get("native_watch_face_editor",True) is True,"Native editor disabled")
    rows=declared["settings"]
    slots=declared["complication_slots"]
    require(editor["settings"]==rows and editor["complication_slots"]==slots and complications["slots"]==slots,
            "Editor/complication catalogue differs from face.json")
    cfgs=by_id(rows,"face settings")
    uc=root.findall("UserConfigurations")
    require(len(uc)==1,"Expected one UserConfigurations block")
    definitions=[e for e in uc[0] if e.tag!="Flavors"]
    xml_cfg={e.get("id"):e for e in definitions}
    require(len(xml_cfg)==len(definitions) and set(cfgs)==set(xml_cfg),"XML/native editor setting IDs mismatch")
    xml_slots=scene_slots(root)
    flavors,_=parse_flavors(root,xml_cfg,xml_slots)
    advertised=declared.get("flavors")
    require(advertised==editor.get("flavors"),"Face/editor Flavor metadata differs")
    if flavors is not None:
        # WFF displayName may be a literal or string resource name; the
        # catalogue editor may publish the resolved English label.
        require(isinstance(advertised,dict) and advertised.get("default")==flavors["default"]
                and len(advertised.get("options",[]))==len(flavors["options"]),
                "XML/native Flavor metadata mismatch")
        for authored,published in zip(flavors["options"],advertised["options"]):
            label=authored["label"]
            resolved=(string_labels or {}).get(label.removeprefix("@string/"))
            require(published.get("id")==authored["id"] and
                    published.get("configurations")==authored["configurations"] and
                    published.get("label") in {label,resolved} and
                    isinstance(published.get("label"),str) and bool(published["label"]),
                    "XML/native Flavor metadata mismatch")
    else:
        require(advertised is None,"XML/native Flavor metadata mismatch")
    for ident,e in xml_cfg.items():
        row=cfgs[ident]
        require(row["type"]==e.tag and row["default"]==e.get("defaultValue"),f"{ident}: stale editor type/default")
        opts=by_id(row["options"],f"{ident}: options")
        children={o.get("id"):o for o in e}
        if e.tag=="BooleanConfiguration" and not children:
            require(set(opts)=={"TRUE","FALSE"} and row["default"] in opts,
                    f"{ident}: XML/native boolean option/default mismatch")
            continue
        require(len(children)==len(e) and list(opts)==list(children) and row["default"] in opts,f"{ident}: XML/native option IDs/order/default mismatch")
        for k,opt in children.items():
            require(opts[k].get("colors")==opt.get("colors"),f"{ident}/{k}: palette mismatch")
            colors=opt.get("colors")
            if colors is not None:
                seq=colors.split()
                require(seq and all(re.fullmatch(r"#[0-9A-Fa-f]{6}(?:[0-9A-Fa-f]{2})?",x) for x in seq),f"{ident}/{k}: noncanonical colors")
    declared_slots=by_id(slots,"complication slots","slot_id") if slots else {}
    require(len(declared_slots)==len(xml_slots)==len({e.get("slotId") for e in xml_slots}),"Complication slot IDs duplicate or missing")
    for slot in xml_slots:
        ident=slot.get("slotId")
        require(ident in declared_slots,f"Unknown complication ID {ident}")
        row=declared_slots[ident]
        types=slot.get("supportedTypes","").split()
        require(set(row["supported_types"])==set(types),f"{ident}: mismatched provider types")
        # Metadata geometry describes the actual slot, not its visual child bounds.
        require(all(slot.get(k)==v for k,v in row["geometry"].items()),f"{ident}: stale provider geometry")
        bounds=[b for b in slot if b.tag.startswith("Bounding")]
        require(len(bounds)==1 and row["bounds"].get("type")==bounds[0].tag and
                all(bounds[0].get(k)==v for k,v in row["bounds"].items() if k!="type"),f"{ident}: stale clickable bounds")
        policies=slot.findall("DefaultProviderPolicy")
        require(len(policies)==1 and row["default_policy"]==policies[0].attrib,f"{ident}: stale provider default")
    return len(cfgs),sum(len(s["options"]) for s in rows),len(declared_slots)


def verify_assets(face, data):
    require(data["schema"]==1 and isinstance(data["files"],list),"Malformed generated asset manifest")
    rows={}
    for e in data["files"]:
        name=safe_path(e["path"])
        require(name.startswith(("res/","source/")) and name not in rows,f"Duplicate/unsafe generated resource {name}")
        require(any(k in e for k in ("sha256","rgba_sha256")) and all(HEX.fullmatch(e[k]) for k in ("sha256","rgba_sha256") if k in e),f"Missing asset digest {name}")
        if "rgba_sha256" in e:
            require(type(e.get("width")) is int and type(e.get("height")) is int and 0<e["width"]*e["height"]<=16777216,f"Malformed pixel bounds {name}")
        rows[name]=e
    require("res/drawable-nodpi/preview.png" in rows,"Picker preview absent from generated hash manifest")
    return rows


class Audit:
    def __init__(self): self.findings=[];self.stats=collections.Counter()
    def error(self,location,exc):self.findings.append({"severity":"ERROR","location":location,"message":str(exc)[:500]})
    def blocked(self,location,reason):self.findings.append({"severity":"BLOCKED","location":location,"message":reason})
    def check(self,location,fn):
        try:return fn()
        except Exception as e:self.error(location,e);return None


def encode_editorial_text(value, limit):
    require(isinstance(value,str) and 1<=len(value)<=limit and value==value.strip() and
            all(unicodedata.category(c) not in ("Cc","Cf","Cs") for c in value),"Malformed editorial label")
    return base64.urlsafe_b64encode(value.encode("utf-8")).decode("ascii").rstrip("=")


def source_styles(catalogue):
    """Independent canonical projection of authored style metadata."""
    groups=catalogue.get("style_groups",[])
    require(isinstance(groups,list) and len(groups)<=32,"Invalid style group count")
    rows={}
    for group in groups:
        require(isinstance(group,dict) and set(group)=={"id","labels"},"Malformed style group")
        ident=group["id"];labels=group["labels"]
        require(isinstance(ident,str) and re.fullmatch(r"[a-z][a-z0-9-]{0,31}",ident) and ident!="all" and ident not in rows,
                "Invalid style identity")
        require(isinstance(labels,dict) and set(labels)=={"en","ru","zh"},"Invalid style labels")
        rows[ident]=([encode_editorial_text(labels[locale],64) for locale in ("en","ru","zh")],[])
    for face in catalogue["faces"]:
        tags=face.get("styles",[])
        require(isinstance(tags,list) and len(tags)<=32 and all(isinstance(i,str) and i in rows for i in tags)
                and len(set(tags))==len(tags),"Invalid style membership")
        for tag in tags:rows[tag][1].append(face["id"])
    return ("WHS1\n"+"".join("\t".join([ident,*labels,",".join(sorted(members))])+"\n"
                              for ident,(labels,members) in rows.items() if members)).encode("utf-8")


def source_descriptions(source):
    return ("WHD1\n"+"".join(ident+"\t"+encode_editorial_text(face["summary"],160)+"\n"
                               for ident,face in sorted(source.items()))).encode("utf-8")


def source_audit(root:Path,a:Audit):
    source=root/"Wear-Collection-Source"; legal=root/"Licenses"
    catalogue=parse_json(local(source,"catalog.json"))
    catalog=by_id(catalogue["faces"],"catalogue")
    a.styles_wire=source_styles(catalogue)
    editors=by_id(parse_json(local(source,"EDITOR-CATALOG.json"))["faces"],"editor catalogue")
    complications=by_id(parse_json(local(source,"COMPLICATION-CATALOG.json"))["faces"],"complication catalogue")
    profiles=by_id(parse_json(local(root,"publisher/compatibility.json"))["faces"],"compatibility catalogue")
    require(len(catalog)<=256 and set(catalog)==set(editors)==set(complications)==set(profiles),"Catalogue IDs differ from editor/complication/platform index")
    require(all(FACE_ID.fullmatch(i) for i in catalog),"Malformed catalogue face ID")
    expected_files={safe_path(f["metadata"]) for f in catalog.values()}
    require(expected_files=={p.relative_to(source).as_posix() for p in source.glob("*/face.json")},"Unindexed or missing source face directories")
    licenses=parse_json(local(legal,"index.json"))["entries"]
    source_licenses={}
    for entry in licenses:
        try:
            path=entry["path"]; archive=entry["archive"]; digest=entry["sha256"]
            require(HEX.fullmatch(digest),"Malformed archive digest")
            require(sha(local(legal,archive))==digest,"License file digest differs")
            if entry["project"]=="Wear-Collection-Source":
                require(path not in source_licenses,"Duplicate source license path")
                source_licenses[safe_path(path)]=entry
            a.stats["licenses"]+=1
        except Exception as e:a.error(f"license:{entry.get('archive')}",e)
    notice=local(legal,"WATCH-FACES-NOTICE.txt")
    require(b"SPDX-License-Identifier: GPL-3.0-or-later" in notice,"GPLv3-or-later notice missing")
    gpl=local(legal,"GPL-3.0.txt")
    require(b"GNU GENERAL PUBLIC LICENSE" in gpl and b"Version 3" in gpl,"GPL-3.0 text missing")
    result={}
    for ident,entry in sorted(catalog.items()):
        def one():
            metadata=parse_json(local(source,entry["metadata"]))
            directory=source/Path(entry["metadata"]).parent
            require(metadata["id"]==ident and metadata["name"]==entry["name"]==editors[ident]["name"]==complications[ident]["name"],"Face/editor identity differs")
            require(metadata["original_work_license"]=="GPL-3.0-or-later","Original source must be GPL-3.0-or-later")
            prefix=Path(entry["metadata"]).parent.as_posix()
            credits=[k for k in source_licenses if k.startswith(prefix+"/") and k.endswith("/CREDITS-ORIGINAL.md")]
            require(len(credits)==1,"Missing original concept credits in central license index")
            for path in credits:require(len(local(legal,source_licenses[path]["archive"]))>40,"Empty original credits")
            xml=local(directory,"res/raw/watchface.xml")
            manifest=local(directory,"AndroidManifest.xml")
            tree=parse_xml(xml)
            n=verify_structure(tree)
            string_tree=parse_xml(local(directory,"res/values/strings.xml"))
            labels={e.get("name"):"".join(e.itertext()) for e in string_tree.findall("string")}
            settings,options,slots=verify_editor(tree,metadata,editors[ident],complications[ident],labels)
            native=read_manifest(manifest)
            require(native["package_id"]==metadata["package_id"],"Manifest package differs from face.json")
            for key in ("min_sdk","target_sdk","version_code","version_name"):
                if key in metadata["platform"]:require(native[key]==metadata["platform"][key],f"Stale platform metadata: {key}")
            if "watch_face_format" in metadata["platform"]:require(metadata["platform"]["watch_face_format"]==native["declared_wff"],"Stale declared WFF")
            file_hash=sha(xml);profile=profiles[ident]
            require(profile["source_sha256"]==file_hash,"Stale source-bound compatibility report; regenerate profiles")
            versions=profile["versions"]
            require(len(versions)==4 and {v["wff_version"] for v in versions}==set(VERSIONS),"Missing or duplicated WFF profile versions")
            for v in versions:
                require(v["api_level"]==VERSIONS[v["wff_version"]] and v["status"] in STATUSES and isinstance(v["reason"],str) and v["reason"],"Malformed WFF profile")
                if v["status"].startswith("verified_"):
                    require(HEX.fullmatch(v.get("output_sha256","")),"Verified profile lacks exact output digest")
                else:require("output_sha256" not in v,"Unavailable profile carries false output evidence")
            lower=directory/"compatibility/fastwwf-profile.tsv"
            profile_bytes=None
            if lower.exists():
                profile_bytes=local(directory,"compatibility/fastwwf-profile.tsv",4<<20)
                h=profile_bytes.splitlines()[0].decode("ascii").split("\t")
                require(len(h)==4 and h[:3]==["FASTWWF_PROFILE","1",file_hash],"Stale source-bound companion profile")
            info=parse_xml(local(directory,"res/xml/watch_face_info.xml"))
            require(info.tag=="WatchFaceInfo" and [p.get("value") for p in info.findall("Preview")]==["@drawable/preview"],"Stale or absent native picker preview")
            assets=verify_assets(directory,parse_json(local(directory,"generated-assets.json")))
            a.stats.update({"faces":1,"conditional_branches":n,"editor_settings":settings,"editor_options":options,"complication_slots":slots,"profile_rows":len(versions),"asset_records":len(assets)})
            # All authored Android resources (including editor strings and
            # watch_face_info.xml) must match the signed raw bundle as well.
            authored={}
            for path in directory.joinpath("res").rglob("*"):
                if path.is_file():
                    rel=path.relative_to(directory).as_posix()
                    authored[rel]=local(directory,rel)
            result[ident]={"manifest":manifest,"watchface":xml,"info":native,"assets":assets,"versions":versions,
                "authored":authored,"profile_bytes":profile_bytes,"summary":metadata["summary"],
                "licenses":{f"assets/licenses/third-party/{path}":local(legal,record["archive"]) for path,record in source_licenses.items()
                        if path.split("/")[0] in (prefix,"licenses","shared","tools") or path=="NOTICE.txt"}|
                    {"assets/licenses/WATCH-FACES-NOTICE.txt":notice,"assets/licenses/GPL-3.0.txt":gpl}}
        a.check(ident,one)
    if len(result)!=len(catalog):a.blocked("source","One or more invalid source faces; signed comparison cannot prove complete catalogue")
    if len(result)==len(catalog):
        a.descriptions_wire=source_descriptions(result)
        a.stats["style_groups"]=len(a.styles_wire.splitlines())-1
        a.stats["face_descriptions"]=len(result)
    return result


def zip_inventory(z,max_entry,max_total):
    infos=z.infolist()
    require(0<len(infos)<=4096,"ZIP entry budget")
    names={}
    folded=set()
    total=0
    for e in infos:
        path=safe_path(e.filename)
        require(path not in names and path.lower() not in folded,"Duplicate or case-colliding ZIP name")
        folded.add(path.lower())
        require(not e.is_dir() and not stat.S_ISLNK(e.external_attr>>16),"ZIP link/directory forbidden")
        require(0<e.file_size<=max_entry and not e.flag_bits&1 and e.compress_type in (zipfile.ZIP_STORED,zipfile.ZIP_DEFLATED),"Unsafe ZIP entry")
        total+=e.file_size
        require(total<=max_total,"ZIP expansion budget")
        names[path]=e
    return names


def verify_signature(data,sig,key):
    require(key.is_file() and not key.is_symlink() and 32<=key.stat().st_size<=4096,"Independent DER trust key required")
    require(8<=len(sig)<=128,"Invalid ECDSA signature size")
    with tempfile.TemporaryDirectory(prefix="wearhyst-signature-") as temp:
        p=Path(temp)/"sig.der";p.write_bytes(sig)
        res=subprocess.run(["openssl","dgst","-sha256","-verify",str(key),"-keyform","DER","-signature",str(p)],
                           input=data,capture_output=True,timeout=30)
        require(res.returncode==0,"Catalogue signature rejected by independent OpenSSL verifier")


def normalized_profile(v):
    return {k:x for k,x in v.items() if k!="diagnostics"}


def tuck_proof(raw, face_ids):
    """Strict optional signed optimizer derivation, matched to source records."""
    require(len(raw)<=4<<20 and raw.endswith(b"\n"),"Invalid optimizer proof")
    data=raw.decode("utf-8","strict").splitlines()
    require(data and data.pop(0)=="TUCK1" and len(data)<=12000,"Unknown optimizer proof format")
    paths={};outputs=set();last=None
    for line in data:
        row=line.split("\t")
        require(len(row)==8,"Malformed optimizer proof row")
        face,src,dst,ih,oh,ib,ob,rgba=row
        require(face in face_ids and re.fullmatch(r"res/drawable(?:-nodpi)?/[a-z][a-z0-9_]*[.]png",src) and
                re.fullmatch(r"res/drawable(?:-nodpi)?/[a-z][a-z0-9_]*[.](png|webp)",dst) and
                src.rsplit(".",1)[0]==dst.rsplit(".",1)[0] and not Path(src).name.startswith(("preview","editor_")),"Invalid optimizer resource identity")
        key=(face,src);require((last is None or last<key) and (face,dst) not in outputs,"Duplicate/unordered optimizer proof")
        last=key;outputs.add((face,dst))
        require(all(HEX.fullmatch(v) for v in (ih,oh,rgba)) and ih!=oh and ib.isascii() and ob.isascii() and ib.isdecimal() and ob.isdecimal(),"Invalid optimizer digests/sizes")
        ib_n,ob_n=int(ib),int(ob)
        require(0<ob_n<ib_n<=32<<20 and str(ib_n)==ib and str(ob_n)==ob,"Optimizer did not strictly reduce bytes")
        paths[key]={"output":dst,"input_sha":ih,"output_sha":oh,"input_bytes":ib_n,"output_bytes":ob_n,"rgba":rgba}
    return paths


def signed_audit(whc:Path,key:Path,minimum:int,source:dict,a:Audit):
    require(whc.is_file() and not whc.is_symlink() and whc.stat().st_size<=MAX_WHC,"Missing/unsafe/oversized WHC")
    try:
        from PIL import Image
    except ImportError:
        Image=None
        a.blocked("signed/pixels","Pillow decoder unavailable; generated RGBA hashes not verified")
    with zipfile.ZipFile(whc) as z:
        entries=zip_inventory(z,MAX_BUNDLE,MAX_WHC)
        inv=z.read("WHC1");sig=z.read("signature.der")
        require(len(inv)<=512<<10,"Signed inventory exceeds bound")
        verify_signature(inv,sig,key)
        lines=inv.decode("utf-8","strict").splitlines()
        require(inv.endswith(b"\n") and re.fullmatch(r"WHC1 [1-9][0-9]{0,18}",lines[0]),"Invalid signed inventory header")
        rev=int(lines[0].split()[1]);require(rev>=minimum,"Catalogue version rollback")
        hashes={}
        for row in lines[1:]:
            digest,path=row.split(" ",1)
            require(HEX.fullmatch(digest) and path not in hashes and path not in ("WHC1","signature.der"),"Malformed/duplicated signed inventory entry")
            hashes[safe_path(path)]=digest
        require(list(hashes)==sorted(hashes) and set(entries)==set(hashes)|{"WHC1","signature.der"},"Noncanonical or incomplete inventory")
        for path,digest in hashes.items():require(sha(z.read(path))==digest,f"Signed digest mismatch: {path}")
        a.stats["signed_objects"]=len(hashes);a.stats["signed_revision"]=rev
        index_bytes=z.read("index.json");require(z.read("index.sha256")==f"{sha(index_bytes)}  index.json\n".encode(),"Convenience index checksum mismatch")
        index=by_id(parse_json(index_bytes)["faces"],"signed faces")
        require(set(index)==set(source),"Signed face set differs from valid current source")
        proof=tuck_proof(z.read("tuck-proof.tsv"),set(index)) if "tuck-proof.tsv" in hashes else {}
        a.stats["signed_tuck_rows"]=len(proof)
        meta=z.read("faces.tsv").decode("utf-8","strict").strip().splitlines()
        require(len(meta)==len(index) and {line.split("|",1)[0] for line in meta}==set(index),"Signed faces.tsv IDs differ from index")
        for name, expected in (("styles.tsv",getattr(a,"styles_wire",None)),
                               ("descriptions.tsv",getattr(a,"descriptions_wire",None))):
            if expected is not None:
                if name not in hashes and name=="styles.tsv" and expected==b"WHS1\n":
                    continue # explicitly legacy source with no authored style metadata
                require(name in hashes and z.read(name)==expected,"Stale or missing signed "+name)

        require({f["bundle"]["path"] for f in index.values()}=={p for p in entries if p.startswith("bundles/")},"Orphan/missing raw bundles")
        require({f["preview"]["path"] for f in index.values()}=={p for p in entries if p.startswith("previews/")},"Orphan/missing catalogue previews")
        for ident,face in sorted(index.items()):
            def one():
                src=source[ident]
                require(all(face[k]==v for k,v in src["info"].items()),"Signed manifest identity/profile differs from current source")
                require(face["watchface_sha256"]==sha(src["watchface"]) and face["manifest_sha256"]==sha(src["manifest"]),"Stale signed XML/manifest digest")
                require(face["compatibility"]==[normalized_profile(v) for v in src["versions"]],"Stale signed compatibility report")
                bundle=face["bundle"];preview=face["preview"]
                raw=z.read(bundle["path"]);png=z.read(preview["path"])
                require(len(raw)==bundle["bytes"] and sha(raw)==bundle["sha256"] and len(png)==preview["bytes"] and sha(png)==preview["sha256"],"Signed index object size/digest mismatch")
                with zipfile.ZipFile(io.BytesIO(raw)) as b:
                    bn=zip_inventory(b,MAX_XML,64<<20)
                    require(len(bn)==bundle["entries"] and sum(i.file_size for i in bn.values())==bundle["uncompressed_bytes"],"Raw bundle inventory disagrees with index")
                    require(b.read("res/raw/watchface.xml")==src["watchface"] and b.read("AndroidManifest.xml")==src["manifest"],"Raw manifest/XML bytes differ from current source")
                    require(b.read("res/drawable-nodpi/preview.png")==png,"Stale catalogue preview differs from bundled picker asset")
                    face_proof={path:row for (fid,path),row in proof.items() if fid==ident}
                    known=set(src.get("authored",{}))|{p for p in src["assets"] if p.startswith("res/")}
                    require(set(face_proof)<=known,"Optimizer proof references unknown authored/generated source resource")
                    def output_bytes(path):
                        row=face_proof.get(path)
                        if not row:return b.read(path)
                        dst=row["output"]
                        require(dst==path or path not in bn,"Renamed PNG still present alongside WebP")
                        data=b.read(dst)
                        require(len(data)==row["output_bytes"] and sha(data)==row["output_sha"],f"Optimizer output digest differs: {path}")
                        if Image is not None:
                            with Image.open(io.BytesIO(data)) as im:
                                require(im.format==("WEBP" if dst.endswith(".webp") else "PNG") and im.width*im.height<=4194304 and getattr(im,"n_frames",1)==1,"Unexpected optimizer codec/dimensions")
                                require(sha(im.convert("RGBA").tobytes())==row["rgba"],f"Optimizer proof RGBA differs: {path}")
                        return data
                    for path,contents in src.get("authored",{}).items():
                        row=face_proof.get(path);data=output_bytes(path)
                        if row:
                            require(len(contents)==row["input_bytes"] and sha(contents)==row["input_sha"],f"Optimizer input digest differs: {path}")
                            if Image is not None:
                                with Image.open(io.BytesIO(contents)) as old,Image.open(io.BytesIO(data)) as new:
                                    require(old.size==new.size and old.convert("RGBA").tobytes()==new.convert("RGBA").tobytes(),f"Authored optimized pixels differ: {path}")
                        else:require(data==contents,f"Stale authored resource: {path}")
                        a.stats["signed_authored_resources"]+=1
                    profile=src.get("profile_bytes")
                    require((profile is None and "assets/fastwwf-profile.tsv" not in bn) or
                         (profile is not None and b.read("assets/fastwwf-profile.tsv")==profile),"Stale or unexpected signed FastWWF profile")
                    if profile is not None:a.stats["signed_lowering_profiles"]+=1
                    for path,contents in src["licenses"].items():require(b.read(path)==contents,f"Missing or modified original notice/license {path}")
                    for path,record in src["assets"].items():
                        if not path.startswith("res/"):continue # build-only inputs are not installed
                        row=face_proof.get(path);data=output_bytes(path)
                        if "sha256" in record:require((row["input_sha"] if row else sha(data))==record["sha256"],f"Pinned resource digest mismatch: {path}")
                        if row:
                            if "rgba_sha256" in record:require(row["rgba"]==record["rgba_sha256"],f"Optimizer proof disagrees with generated RGBA: {path}")
                            elif path not in src.get("authored",{}):a.blocked("signed:"+ident,"Generated input has no source RGBA digest; publisher proof only: "+path)
                            a.stats["signed_tuck_asset_records"]+=1
                        if "rgba_sha256" in record and Image is not None:
                            with Image.open(io.BytesIO(data)) as image:
                                require(image.size==(record["width"],record["height"]),f"Generated dimensions differ: {path}")
                                require(sha(image.convert("RGBA").tobytes())==record["rgba_sha256"],f"Generated RGBA differs: {path}")
                        a.stats["signed_asset_records"]+=1
                a.stats["signed_faces"]+=1
            a.check("signed:"+ident,one)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("catalogue",type=Path,help="wearos-catalogue repository (not just authoring subdir)")
    p.add_argument("--whc",type=Path,help="Exact signed WHC to compare with this source")
    p.add_argument("--key",type=Path,help="Independent trusted public DER key")
    p.add_argument("--min-revision",type=int,default=1)
    p.add_argument("--report",type=Path)
    args=p.parse_args()
    if args.min_revision<1 or (args.whc is None)!=(args.key is None):p.error("--whc and --key must be supplied together; minimum revision must be positive")
    a=Audit();src=a.check("source",lambda:source_audit(args.catalogue.resolve(),a))
    if args.whc is not None:
        if src is None or any(f["severity"]=="ERROR" for f in a.findings):a.blocked("signed","Invalid current source; exact signed comparison not run")
        else:a.check("signed",lambda:signed_audit(args.whc,args.key,args.min_revision,src,a))
    counts=collections.Counter(f["severity"] for f in a.findings)
    code=1 if counts["ERROR"] else 2 if counts["BLOCKED"] else 0
    scope="source+signed-consistency" if args.whc else "source-consistency"
    status=("FAIL" if code==1 else "INCOMPLETE" if code==2 else "CONSISTENCY_PASS")
    report={"scope":scope,"status":status,"exitCode":code,"stats":dict(a.stats),"counts":dict(counts),"findings":a.findings,
            "limitations":"No OEM/device rendering, official WFF/APK schema, memory or Push proof. Absent signed WHC is not a binary release claim."}
    if args.report:
        with args.report.open("x") as out:json.dump(report,out,indent=2,ensure_ascii=False);out.write("\n")
    print(f"{scope}: {status}, {dict(a.stats)}")
    for f in a.findings:print(f["severity"],f["location"],f["message"])
    return code


if __name__=="__main__":raise SystemExit(main())
