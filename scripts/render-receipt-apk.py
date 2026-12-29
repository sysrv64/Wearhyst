#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Host render actual packaged APK bytes only after independent WEARBUILD1 verification."""
import argparse, importlib.util, json, shutil, subprocess, sys, zipfile
from pathlib import Path
S=importlib.util.spec_from_file_location("visual_corpus",Path(__file__).with_name("visual-corpus.py"))
V=importlib.util.module_from_spec(S);S.loader.exec_module(V)
A=V.audit

def receipt_fields(path):
    A.require(path.is_file() and not path.is_symlink() and 100<=path.stat().st_size<=8<<20,"Unsafe receipt")
    lines=path.read_text().splitlines();A.require(lines[0]=="WEARBUILD1","Unknown receipt")
    fields={}
    for line in lines[1:]:
        parts=line.split("\t")
        if len(parts)!=2:break
        k,v=parts;A.require(k not in fields,"Duplicate receipt field");fields[k]=v
    return fields

def materialize(apk, manifest, target, expected_xml):
    with zipfile.ZipFile(apk) as z:
        names=A.zip_inventory(z,32<<20,128<<20)
        xml=z.read("res/raw/watchface.xml")
        A.require(A.sha(xml)==expected_xml,"Packaged XML digest changed")
        entries={}
        for name in names:
            if not name.startswith("res/"):continue
            canonical=name.replace("res/drawable-nodpi-v4/","res/drawable-nodpi/",1) if name.startswith("res/drawable-nodpi-v4/") else name
            A.require(canonical.lower() not in entries,"Resource alias collision after nodpi normalization")
            entries[canonical.lower()]=(canonical,name)
        target.mkdir()
        (target/"AndroidManifest.xml").write_bytes(manifest)
        for canonical,name in entries.values():
            p=target/canonical;p.parent.mkdir(parents=True,exist_ok=True)
            with p.open("xb") as f:f.write(z.read(name))
        return A.parse_xml(xml)

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("apk",type=Path);p.add_argument("--whc",type=Path,required=True);p.add_argument("--key",type=Path,required=True)
    p.add_argument("--out",type=Path,required=True);p.add_argument("--classpath",required=True);p.add_argument("--profile-classpath",required=True)
    p.add_argument("--min-revision",type=int,default=8);p.add_argument("--viewport",type=int,default=480);a=p.parse_args()
    try:
        A.require(a.apk.is_file() and not a.apk.is_symlink() and a.apk.suffix==".apk" and 0<a.apk.stat().st_size<=128<<20,"Unsafe APK")
        A.require(32<=a.viewport<=1024 and a.min_revision>=1,"Invalid bounds")
        rp=a.apk.with_suffix(".receipt.tsv"); receipt_fields(rp)
        out=a.out.resolve();out.mkdir()
        # Work only on verified private copies, not a mutable external APK/directories.
        staging=out/"evidence";staging.mkdir()
        apk=staging/a.apk.name;receipt=staging/rp.name
        shutil.copyfile(a.apk,apk);shutil.copyfile(rp,receipt)
        fields=receipt_fields(receipt)
        cp=["java","-Djava.awt.headless=true","-Xmx2g","-cp",a.classpath,"studio.sysrv.verity.MainKt"]
        report=out/"chain.json"
        proc=subprocess.run([*cp,"receipt-matrix",str(staging),"--whc",str(a.whc.resolve()),"--key",str(a.key.resolve()),
                             "--min-revision",str(a.min_revision),"--full","no","--official","no","--report",str(report)],
                            capture_output=True,text=True,timeout=180)
        (out/"chain.log").write_text(proc.stdout+"\n"+proc.stderr)
        chain=json.loads(report.read_text())
        sha=A.sha(apk.read_bytes())
        A.require(proc.returncode in (0,2) and not any(f["severity"]=="ERROR" for f in chain["findings"]) and
                  any(f["code"]=="RECEIPT_CHAIN_BOUND" and f["location"]==apk.name and f["witness"]==sha for f in chain["findings"]),
                  "Independent receipt verifier did not bind actual APK")
        wff=int(fields["wff"]);ident=fields["face"]
        profile=["java","-Xmx1g","-cp",a.profile_classpath,"VisualProfileKt"]
        with zipfile.ZipFile(a.whc) as z:
            revision,faces=V.signed_objects(z,a.key,a.min_revision)
            face=faces[ident];row=V.profile_row(face,wff)
            temp=out/"profile"
            V.safe_extract(z,ident,face,temp,wff,profile)
        manifest=(temp/"AndroidManifest.xml").read_bytes().decode("utf8").replace(face["package_id"],fields["package"]).encode("utf8")
        # Actual signed binary manifest is checked by receipt verifier. Require
        # prepared plaintext identity too, not an invented host-only descriptor.
        stage=[l.split("\t") for l in receipt.read_text().splitlines() if l.startswith("stage\tpackedInput\t")]
        A.require(len(stage)==1 and A.sha(manifest)==stage[0][2],"Prepared host manifest serialization differs from receipt")
        source=out/"bundles"/ident;source.parent.mkdir()
        xml=materialize(apk,manifest,source,fields["customizedXmlSha256"])
        case_dir=out/"cases"/ident;case_dir.mkdir(parents=True)
        cases=V.plan_cases(ident,xml,wff,a.viewport)
        for label,data in cases.items():V.write_new(case_dir/(label+".properties"),"".join(f"{k}={v}\n" for k,v in data.items()))
        # Do not apply original-design Turnpoint oracle to user customizations.
        summary={"scope":"ACTUAL_PACKAGED_APK_HOST_ONLY","target_wff":wff,"revision":revision,"faces":{ident:{
            "availability":"AVAILABLE","profile_status":row["status"],"target_wff":wff,"lowered_xml_sha256":row["output_sha256"],
            "customized_xml_sha256":fields["customizedXmlSha256"],"apk_sha256":sha,"cases":list(cases),"case_count":len(cases),"customized_oracle_disabled":True}}}
        V.new_json(out/"plan.json",summary)
        return V.run(out,summary,cp,600)
    except (OSError,ValueError,KeyError,subprocess.TimeoutExpired,zipfile.BadZipFile) as e:
        print("APK rasterization rejected:",e,file=sys.stderr);return 1
if __name__=="__main__":raise SystemExit(main())
