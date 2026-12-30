#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
import importlib.util
from pathlib import Path
import tempfile
import unittest
import zipfile
import io
from unittest.mock import patch

SPEC=importlib.util.spec_from_file_location("visual_corpus",Path(__file__).with_name("visual-corpus.py"))
M=importlib.util.module_from_spec(SPEC);SPEC.loader.exec_module(M)

XML=b"""<WatchFace width="480" height="480">
<Metadata key="PREVIEW_TIME" value="09:49:00"/>
<UserConfigurations><ListConfiguration id="palette" defaultValue="cream">
<ListOption id="cream"/><ListOption id="mono"/></ListConfiguration></UserConfigurations>
<Scene><Transform target="alpha" value="[BATTERY_PERCENT]"/>
<Transform target="alpha" value="[WEATHER.IS_AVAILABLE]"/></Scene></WatchFace>"""

class CorpusTest(unittest.TestCase):
    def test_preview_live_and_ambient_bound_to_same_instant(self):
        rows=M.plan_cases("turnpoint",M.audit.parse_xml(XML),4,480)
        keys=["instant","zone","target_wff","viewport","cfg.palette","data.BATTERY_PERCENT"]
        for key in keys:
            self.assertEqual(rows["preview-time"][key],rows["same-time-live"][key])
            self.assertEqual(rows["preview-time"][key],rows["same-time-aod"][key])
        self.assertEqual(rows["preview-time"]["surface"],"PICKER_PREVIEW")
        self.assertEqual(rows["same-time-aod"]["mode"],"AOD")
        self.assertEqual(rows["route-watch-report"]["instant"],"2026-12-28T09:49:00Z")
        self.assertEqual(rows["ready-watch-report"]["instant"],"2026-12-28T20:11:01Z")

    def test_config_and_missing_weather_are_explicit(self):
        rows=M.plan_cases("loupe",M.audit.parse_xml(XML),5,320)
        self.assertEqual(rows["preview-time"]["cfg.palette"],"cream")
        self.assertEqual(rows["alternate-palette"]["cfg.palette"],"mono")
        self.assertEqual(rows["year-rollover"]["data.WEATHER.IS_AVAILABLE"],"b:false")
        self.assertEqual(rows["midnight-aod"]["instant"],"2027-01-01T00:00:00Z")
        self.assertEqual(rows["historical-loupe"]["instant"],"2026-12-28T16:33:00Z")
        self.assertNotIn("data.COMPLICATION.TEXT",rows["preview-time"])
        self.assertEqual(rows["historical-loupe"]["viewport"],"320x320")

    def test_authored_empty_complication_bound_to_scenario(self):
        with_slot=XML.replace(b"</Scene>",b'<ComplicationSlot slotId="1"><DefaultProviderPolicy defaultSystemProviderType="EMPTY"/></ComplicationSlot></Scene>')
        rows=M.plan_cases("loupe",M.audit.parse_xml(with_slot),4,480)
        self.assertTrue(all(row["data.slot.1.type"]=="s:EMPTY" for row in rows.values()))

    def test_native_flavor_defaults_and_alternates_are_bound(self):
        flavored=XML.replace(b"</UserConfigurations>",b"""<Flavors defaultValue="b">
            <Flavor id="b" displayName="B"><Configuration id="palette" optionId="mono"/>
              <ComplicationSlot slotId="1"><DefaultProviderPolicy defaultSystemProvider="EMPTY" defaultSystemProviderType="EMPTY"/></ComplicationSlot>
            </Flavor><Flavor id="a" displayName="A"><Configuration id="palette" optionId="cream"/>
              <ComplicationSlot slotId="1"><DefaultProviderPolicy defaultSystemProvider="DATE" defaultSystemProviderType="SHORT_TEXT"/></ComplicationSlot>
            </Flavor></Flavors></UserConfigurations>""").replace(b"</Scene>",b'<ComplicationSlot slotId="1" supportedTypes="SHORT_TEXT"><DefaultProviderPolicy defaultSystemProvider="DATE" defaultSystemProviderType="SHORT_TEXT"/></ComplicationSlot></Scene>')
        rows=M.plan_cases("example",M.audit.parse_xml(flavored),2,480)
        self.assertEqual(rows["same-time-live"]["flavor"],"b")
        self.assertEqual(rows["same-time-live"]["cfg.palette"],"mono")
        self.assertEqual(rows["same-time-live"]["data.slot.1.type"],"s:EMPTY")
        self.assertEqual(rows["alternate-palette"]["cfg.palette"],"cream")
        self.assertEqual(rows["flavor-01"]["flavor"],"a")
        self.assertNotIn("data.slot.1.type",rows["flavor-01"])
        self.assertEqual(rows["flavor-01-aod"]["mode"],"AOD")
        with self.assertRaises(ValueError):
            M.plan_cases("example",M.audit.parse_xml(flavored.replace(b'optionId="mono"',b'optionId="missing"')),2,480)

    def test_duplicate_config_and_malicious_xml_rejected(self):
        bad=XML.replace(b'id="palette"',b'id="../palette"')
        with self.assertRaises(ValueError):M.plan_cases("loupe",M.audit.parse_xml(bad),4,480)
        with self.assertRaises(ValueError):M.audit.parse_xml(b'<!DOCTYPE a [<!ENTITY b "attack">]><a/>')

    def test_unsigned_and_invalid_signature_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/"x.whc"
            with zipfile.ZipFile(p,"w") as z:
                z.writestr("WHC1",b"WHC1 8\n"); z.writestr("signature.der",b"bad")
            with zipfile.ZipFile(p) as z, self.assertRaises(ValueError):
                M.signed_objects(z,Path(d)/"missing.der",8)

    def test_tampered_bundle_rejected_despite_valid_inventory_signature(self):
        import subprocess, shutil, json
        if shutil.which("openssl") is None:self.skipTest("OpenSSL absent")
        with tempfile.TemporaryDirectory() as d:
            root=Path(d); private=root/"ephemeral.pem"; public=root/"public.der"
            subprocess.run(["openssl","ecparam","-name","prime256v1","-genkey","-noout","-out",str(private)],check=True,capture_output=True)
            subprocess.run(["openssl","pkey","-in",str(private),"-pubout","-outform","DER","-out",str(public)],check=True,capture_output=True)
            index=json.dumps({"faces":[{"id":"demo","bundle":{"path":"bundles/demo.zip"}}]}).encode()
            entries={"bundles/demo.zip":b"synthetic content","index.json":index,
                     "index.sha256":f"{M.audit.sha(index)}  index.json\n".encode()}
            inv=("WHC1 8\n"+"".join(f"{M.audit.sha(v)} {k}\n" for k,v in sorted(entries.items()))).encode()
            sig=subprocess.run(["openssl","dgst","-sha256","-sign",str(private)],input=inv,check=True,capture_output=True).stdout
            for tampered in (False,True):
                target=root/f"{tampered}.whc"
                with zipfile.ZipFile(target,"w") as z:
                    for k,v in entries.items():z.writestr(k,b"tampered bytes" if k=="bundles/demo.zip" and tampered else v)
                    z.writestr("WHC1",inv);z.writestr("signature.der",sig)
                with zipfile.ZipFile(target) as z:
                    if tampered:
                        with self.assertRaisesRegex(ValueError,"Signed digest mismatch"):
                            M.signed_objects(z,public,8)
                    else:
                        rev,faces=M.signed_objects(z,public,8)
                        self.assertEqual((rev,list(faces)),(8,["demo"]))

    def test_wrong_profile_not_materialized(self):
        face={"bundle":{},"compatibility":[{"wff_version":4,"status":"verified_degraded"}]}
        with tempfile.TemporaryDirectory() as d, self.assertRaises(ValueError):
            M.safe_extract(None,"loupe",face,Path(d),4)

    def test_signed_old_target_status_and_hash(self):
        row={"wff_version":2,"api_level":34,"status":"verified_degraded","output_sha256":"a"*64}
        face={"compatibility":[row],"watchface_sha256":"b"*64}
        self.assertEqual(M.profile_row(face,2),row)
        self.assertRaises(ValueError,M.profile_row,{"compatibility":[dict(row,api_level=35)]},2)
        self.assertRaises(ValueError,M.profile_row,{"compatibility":[dict(row,output_sha256="wrong")]},2)
        self.assertRaises(ValueError,M.profile_row,{"compatibility":[row,row]},2)
        self.assertEqual(M.profile_row({"compatibility":[dict(row,status="unsupported",output_sha256=None)]},2)["status"],"unsupported")
        with tempfile.TemporaryDirectory() as d,self.assertRaisesRegex(ValueError,"requires the FastWWF"):
            M.safe_extract(None,"demo",face,Path(d),2)
    def test_lowered_bytes_must_match_signed_output_despite_success(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as d:
            dat=io.BytesIO()
            manifest=b"<manifest/>"
            with zipfile.ZipFile(dat,"w") as z:
                z.writestr("res/raw/watchface.xml",XML);z.writestr("AndroidManifest.xml",manifest)
            data=dat.getvalue()
            face={"bundle":{"path":"bundles/demo.zip","bytes":len(data),"sha256":M.audit.sha(data),
                    "entries":2,"uncompressed_bytes":len(XML)+len(manifest)},
                  "watchface_sha256":M.audit.sha(XML),"manifest_sha256":M.audit.sha(manifest),
                  "compatibility":[{"wff_version":2,"api_level":34,"status":"verified_exact","output_sha256":M.audit.sha(XML)}]}
            outer=io.BytesIO()
            with zipfile.ZipFile(outer,"w") as z:z.writestr("bundles/demo.zip",data)
            def fake(args,**kw):
                out=Path(args[-1]);out.mkdir();(out/"watchface.xml").write_bytes(b"<wrong/>")
                (out/"AndroidManifest.xml").write_bytes(manifest)
                return SimpleNamespace(returncode=0,stderr="")
            with zipfile.ZipFile(outer) as z,patch.object(M.subprocess,"run",side_effect=fake):
                with self.assertRaisesRegex(ValueError,"differs from signed output"):
                    M.safe_extract(z,"demo",face,Path(d)/"out",2,["fake"])
    def test_unavailable_profile_never_passes_as_rendered(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)
            summary={"faces":{"demo":{"availability":"UNAVAILABLE","profile_status":"unsupported","reason":"unsupported feature"}}}
            self.assertEqual(M.run(p,summary,["fake"],10),2)
            import json
            row=json.loads((p/"results.json").read_text())["faces"]["demo"]
            self.assertEqual(row["status"],"UNAVAILABLE")
            self.assertIsNone(row["exit_code"])
            self.assertEqual(row["case_count"],0)
    def test_missing_case_report_cannot_pass(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as d:
            p=Path(d); summary={"faces":{"loupe":{"cases":["sample"]}}}
            with patch.object(M.subprocess,"run",return_value=SimpleNamespace(returncode=0,stdout="",stderr="")):
                self.assertEqual(M.run(p,summary,["fake"],10),2)

    def test_turnpoint_oracle_checks_both_needles_not_just_current(self):
        try:
            from PIL import Image,ImageDraw
        except ImportError:
            self.skipTest("Pillow absent")
        import math
        with tempfile.TemporaryDirectory() as d:
            root=Path(d); png=root/"control.png"; case=root/"case.properties"
            cfg={"viewport":"480x480","cfg.palette":"glacier","cfg.start_hour":"hour9","cfg.start_minute_tens":"startt20",
                 "cfg.start_minute_ones":"startu9","cfg.duration_base":"durbase40","cfg.duration_add":"duradd6",
                 "cfg.turn_base":"turnbase0","cfg.turn_add":"turnadd0"}
            case.write_text("".join(f"{k}={v}\n" for k,v in cfg.items()))
            im=Image.new("RGB",(480,480)); draw=ImageDraw.Draw(im)
            def hand(angle,color,width):
                a=math.radians(angle)
                draw.line([(240,240),(240+129*math.sin(a),240-129*math.cos(a))],fill=color,width=width)
            hand(-60,(159,194,232),5); im.save(png)
            self.assertEqual(M.turnpoint_oracle(png,"route-watch-report-aod",case)["status"],"FAIL")
            hand(60,(164,168,237),17);hand(60,(0,0,0),12);im.save(png)
            result=M.turnpoint_oracle(png,"route-watch-report-aod",case)
            self.assertEqual((result["current_sections"],result["route_sections"]),(5,5))
            self.assertEqual(result["status"],"HOST_PASS")

    def test_exact_profile_parity_guard(self):
        import json
        from PIL import Image
        spec=importlib.util.spec_from_file_location("profile_parity",Path(__file__).with_name("compare-visual-profiles.py"))
        compared=importlib.util.module_from_spec(spec);spec.loader.exec_module(compared)
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            def make(v, status, color):
                p=root/str(v);p.mkdir()
                face={"authored_xml_sha256":"a"*64,"bundle_sha256":"b"*64,"profile_status":status,"cases":["live"],"lowered_xml_sha256":M.audit.sha(XML)}
                (p/"plan.json").write_text(json.dumps({"whc_sha256":"c"*64,"target_wff":v,"viewport":32,"faces":{"demo":face}}))
                (p/"results.json").write_text(json.dumps({"target_wff":v,"faces":{"demo":{"case_status":{"live":"HOST_PASS"}}}}))
                (p/"cases/demo").mkdir(parents=True);(p/"rendered/demo").mkdir(parents=True)
                (p/"bundles/demo/res/raw").mkdir(parents=True);(p/"bundles/demo/res/raw/watchface.xml").write_bytes(XML)
                (p/"rendered/demo/live.json").write_text(json.dumps({"status":"HOST_PASS"}))
                (p/"rendered/demo/live.properties").write_text(f"face=demo\ntarget_wff={v}\nmode=ACTIVE\nevidence=HOST_RENDER\norigin=Verity-0.3\n")
                (p/"cases/demo/live.properties").write_text(f"face=demo\ntarget_wff={v}\nmode=ACTIVE\n")
                Image.new("RGBA",(32,32),color).save(p/"rendered/demo/live.png")
                return p
            a=make(4,"verified_exact","red");b=make(5,"verified_exact","red");c=make(2,"verified_degraded","blue")
            self.assertEqual(compared.check_pair(a,b)["faces"]["demo"]["cases"]["live"],"HOST_PIXEL_IDENTICAL")
            self.assertEqual(compared.check_pair(a,c)["faces"]["demo"]["status"],"NOT_EXACT_COMPARABLE")
            Image.new("RGBA",(32,32),"blue").save(b/"rendered/demo/live.png")
            self.assertEqual(compared.check_pair(a,b)["faces"]["demo"]["cases"]["live"],"HOST_PIXEL_DIFFERENCE")
            (b/"cases/demo/live.properties").write_text("face=demo\ntarget_wff=5\nmode=AOD\n")
            (b/"rendered/demo/live.properties").write_text("face=demo\ntarget_wff=5\nmode=AOD\nevidence=HOST_RENDER\norigin=Verity-0.3\n")
            self.assertEqual(compared.check_pair(a,b)["faces"]["demo"]["cases"]["live"],"UNMATCHED_FIXTURE")
    def test_actual_apk_resource_normalization_and_digest(self):
        spec=importlib.util.spec_from_file_location("render_apk",Path(__file__).with_name("render-receipt-apk.py"))
        module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);apk=root/"test.apk"
            def make(collide=False):
                with zipfile.ZipFile(apk,"w") as z:
                    z.writestr("res/raw/watchface.xml",XML)
                    z.writestr("res/drawable-nodpi-v4/art.png",b"actual image")
                    if collide:z.writestr("res/drawable-nodpi/art.png",b"conflicting image")
            make()
            module.materialize(apk,b"<manifest/>",root/"out",M.audit.sha(XML))
            self.assertEqual((root/"out/res/drawable-nodpi/art.png").read_bytes(),b"actual image")
            self.assertRaises(ValueError,module.materialize,apk,b"x",root/"bad","a"*64)
            make(True)
            self.assertRaisesRegex(ValueError,"alias collision",module.materialize,apk,b"x",root/"bad2",M.audit.sha(XML))
    def test_zip_traversal_rejected(self):
        b=io.BytesIO()
        with zipfile.ZipFile(b,"w") as z:z.writestr("../outside","forbidden")
        with zipfile.ZipFile(b) as z, self.assertRaises(ValueError):
            M.audit.zip_inventory(z,1024,1024)
if __name__=="__main__":
    unittest.main()
