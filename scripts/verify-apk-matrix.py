#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Check actual phone-linked, signed APKs from the Awa matrix with official tools."""
import argparse,concurrent.futures,json,subprocess,tempfile,zipfile,re
from pathlib import Path
def invoke(args):
    p=subprocess.run([str(v) for v in args],capture_output=True,text=True,timeout=240)
    return p.returncode,p.stdout+p.stderr
def require(r,marker=None):
    rc,msg=r
    if rc or (marker is not None and marker not in msg):
        raise ValueError(msg[-1600:])
def check(apk,tools,validator,memory,push):
    api=int(apk.stem.rsplit("-",1)[1])
    require(invoke([tools/"apksigner","verify",apk]))
    require(invoke([tools/"zipalign","-c","4",apk]))
    result=invoke([tools/"aapt2","dump","badging",apk]);require(result)
    badging=result[1]
    pattern=r"property: name='com.google.wear.watchface.format.version' value='([2-5])'"
    m=re.search(pattern,badging)
    if not m:raise ValueError("Missing WFF manifest property")
    wff=int(m.group(1))
    if wff+32>api:raise ValueError("Incompatible manifest API")
    with tempfile.TemporaryDirectory() as temp:
        with zipfile.ZipFile(apk) as z:
            x=Path(temp)/"watchface.xml";x.write_bytes(z.read("res/raw/watchface.xml"))
            if any(n.endswith(".dex") or n.startswith("lib/") for n in z.namelist()):
                raise ValueError("Executable code in a WFF package")
        require(invoke(["java","-Xmx512m","-jar",validator,wff,x]),"PASSED")
    if api>=36:
        require(invoke(["java","-Xmx512m","-jar",push,"-a",apk.resolve(),"-p","studio.sysrv.wearhyst"]),
            "Validation is successful")
        return dict(apk=apk.name,api=api,wff=wff,status="PASS",route="push")
    require(invoke(["java","-Xmx512m","-jar",memory,"--watch-face",apk,"--schema-version",wff]),"PASS")
    return dict(apk=apk.name,api=api,wff=wff,status="PASS",route="adb")
def main():
    p=argparse.ArgumentParser();p.add_argument("apk_dir",type=Path);p.add_argument("tools",type=Path);p.add_argument("validator",type=Path);p.add_argument("memory",type=Path);p.add_argument("push",type=Path);p.add_argument("out",type=Path);p.add_argument("--workers",type=int,default=3)
    a=p.parse_args()
    files=sorted(a.apk_dir.glob("*.apk"))
    def task(path):
        try:r=check(path,a.tools,a.validator,a.memory,a.push)
        except Exception as e:r=dict(apk=path.name,status="FAIL",reason=str(e))
        print(r['status'],path.name,flush=True);return r
    with concurrent.futures.ThreadPoolExecutor(max_workers=a.workers) as ex:rows=list(ex.map(task,files))
    a.out.write_text(json.dumps(rows,indent=2)+"\n")
    ok=sum(x['status']=="PASS" for x in rows);print(f"{ok}/{len(rows)} APKs passed")
    if ok!=len(rows):raise SystemExit(1)
if __name__=="__main__":main()
