#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Synthetic analytic WFF control: draw hand, remove hand, alter angle, test CLI diffs."""
import argparse
import json
import math
from pathlib import Path
import subprocess
import sys

XML='''<WatchFace width="480" height="480"><Scene backgroundColor="#000000">
<PartDraw x="0" y="0" width="480" height="480"><Ellipse x="230" y="230" width="20" height="20"><Fill color="#ffffff"/></Ellipse></PartDraw>
<PartDraw name="minute-hand" x="0" y="0" width="480" height="480" pivotX="0.5" pivotY="0.5">
<Transform target="angle" value="[MINUTE]*6"/>
<Variant mode="AMBIENT" target="alpha" value="0"/>
<Line startX="240" startY="240" endX="240" endY="90"><Stroke color="#efb048" thickness="12" cap="ROUND"/></Line>
</PartDraw></Scene></WatchFace>'''
MANIFEST="""<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="studio.sysrv.verity.control" android:versionCode="1" android:versionName="1.0">
<uses-sdk android:minSdkVersion="36" android:targetSdkVersion="36"/>
<application android:hasCode="false" android:label="Analytic control">
<property android:name="com.google.wear.watchface.format.version" android:value="4"/>
</application></manifest>
"""
CASE="""face=analytic-control
instant=2026-12-28T16:33:00Z
zone=UTC
mode=ACTIVE
surface=LIVE
target_wff=4
viewport=480x480
data.IS_24_HOUR_MODE=b:true
"""
def new(path,text):
    with path.open("x",encoding="utf8") as f:f.write(text)

def run(args,out):
    p=subprocess.run(args,capture_output=True,text=True,timeout=180)
    new(out,p.stdout+"\n"+p.stderr)
    return p.returncode

def verify_pixels(path, angle, excluded=False):
    from PIL import Image
    with Image.open(path) as src:
        im=src.convert("RGB")
        assert im.size==(480,480)
        # Independently compute a point well inside the hand, away from AA edges.
        a=math.radians(angle); x=round(240+115*math.sin(a)); y=round(240-115*math.cos(a))
        count=sum(1 for yy in range(y-3,y+4) for xx in range(x-3,x+4)
                  if (lambda c:c[0]>180 and c[1]>100 and c[2]<120)(im.getpixel((xx,yy))))
        if excluded:return count==0
        return count>=35

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--classpath",required=True);p.add_argument("--out",type=Path,required=True)
    a=p.parse_args();out=a.out.resolve();out.mkdir()
    command=["java","-Djava.awt.headless=true","-Xmx2g","-cp",a.classpath,"studio.sysrv.verity.MainKt"]
    start=XML.index('<PartDraw name="minute-hand"'); end=XML.index("</PartDraw>",start)+len("</PartDraw>")
    inputs={"reference":(XML,CASE),"missing-hand":(XML[:start]+XML[end:],CASE),
            "wrong-angle":(XML.replace('[MINUTE]*6','[MINUTE]*6+45'),CASE),
            "ambient":(XML,CASE.replace("mode=ACTIVE","mode=AOD")),
            "picker":(XML,CASE.replace("surface=LIVE","surface=PICKER_PREVIEW"))}
    status={}; errors=[]
    for label,(xml,case) in inputs.items():
        face=out/label; (face/"res/raw").mkdir(parents=True)
        new(face/"AndroidManifest.xml",MANIFEST)
        new(face/"res/raw/watchface.xml",xml)
        new(face/"case.properties",case)
        status[label]=run(command+["render",str(face),"--case",str(face/"case.properties"),
                           "--out",str(face/"frame.png"),"--meta",str(face/"frame.properties"),
                           "--report",str(face/"report.json")],face/"render.log")
    for label,expected in (("reference",False),("missing-hand",True),("wrong-angle",True),("ambient",True)):
        path=out/label/"frame.png"
        if not path.is_file() or not verify_pixels(path,198,expected):errors.append("Pixel oracle failed: "+label)
    if (out/"wrong-angle/frame.png").is_file() and not verify_pixels(out/"wrong-angle/frame.png",243):
        errors.append("Pixel oracle failed: changed hand not present at analytic new angle")
    comparisons={}
    for label,expected in (("missing-hand",1),("wrong-angle",1),("ambient",2),("picker",2)):
        ref=out/"reference"; candidate=out/label
        if not all((d/f).is_file() for d in (ref,candidate) for f in ("frame.png","frame.properties")):
            comparisons[label]=2; errors.append("Missing frame/metadata: "+label); continue
        comparisons[label]=run(command+["compare",str(ref/"frame.png"),str(candidate/"frame.png"),
            "--ref-meta",str(ref/"frame.properties"),"--candidate-meta",str(candidate/"frame.properties"),
            "--report",str(candidate/"compare.json"),"--diff",str(candidate/"diff.png")],candidate/"compare.log")
        if comparisons[label]!=expected:errors.append(f"Expected comparison {expected}, got {comparisons[label]}: {label}")
        report=candidate/"compare.json"
        if report.is_file():
            findings=json.loads(report.read_text())["findings"]
            codes={f["code"] for f in findings}
            if expected==1 and not codes.intersection({"VISUAL_TILE","VISUAL_CHANGED","VISUAL_MAE","VISUAL_SSIM"}):
                errors.append("Expected actual pixel divergence, not merely a quality warning: "+label)
            if expected==2 and not codes.intersection({"VISUAL_SCENARIO_MISMATCH","VISUAL_PARTIAL_FRAME"}):
                # A blocked partial surface may be rejected by the renderer's origin guard.
                if not any(f["severity"]=="BLOCKED" for f in findings):errors.append("Expected explicit blocked comparison: "+label)
    if status["reference"]!=0:errors.append("Analytic reference renderer incomplete")
    result={"scope":"SYNTHETIC_CONTROL_NOT_DEVICE_EVIDENCE","render_status":status,"comparison_status":comparisons,"errors":errors}
    new(out/"results.json",json.dumps(result,indent=2)+"\n")
    print(json.dumps(result,indent=2));return 1 if errors else 0
if __name__=="__main__":sys.exit(main())
