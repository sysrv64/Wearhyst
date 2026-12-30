#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Executable independent negative controls for catalogue-regression.py."""
from pathlib import Path
import copy
import io
import json
import subprocess
import tempfile
import unittest
import warnings
import zipfile
import importlib.util
import xml.etree.ElementTree as ET

SPEC=importlib.util.spec_from_file_location("catalogue_regression",Path(__file__).with_name("catalogue-regression.py"))
M=importlib.util.module_from_spec(SPEC);SPEC.loader.exec_module(M)
DRAW='<PartDraw x="0" y="0" width="100" height="100"><Line startX="0" startY="0" endX="10" endY="10"><Stroke color="#FFFFFF" thickness="1"/></Line></PartDraw>'
CONDITION='<Condition><Expressions><Expression name="yes">true</Expression></Expressions><Compare expression="yes">'+DRAW+'</Compare></Condition>'
def xml(body=CONDITION):
    return f'<WatchFace width="100" height="100"><Scene>{body}</Scene></WatchFace>'.encode()
def encode(d):
    return (json.dumps(d,sort_keys=True,separators=(",",":"))+"\n").encode()
def archive(objects):
    out=io.BytesIO()
    with zipfile.ZipFile(out,"w",compression=zipfile.ZIP_DEFLATED) as z:
        for k,v in objects.items():z.writestr(k,v)
    return out.getvalue()

class StructureTest(unittest.TestCase):
    def test_valid_branch(self):self.assertEqual(1,M.verify_structure(M.parse_xml(xml())))
    def test_multichild(self):
        with self.assertRaisesRegex(ValueError,"expected exactly one"):M.verify_structure(M.parse_xml(xml(CONDITION.replace(DRAW,DRAW+DRAW))))
    def test_empty_default(self):
        with self.assertRaisesRegex(ValueError,"expected exactly one"):M.verify_structure(M.parse_xml(xml(CONDITION.replace("</Condition>","<Default/></Condition>"))))
    def test_default_first(self):
        with self.assertRaisesRegex(ValueError,"ordered Compare"):M.verify_structure(M.parse_xml(xml(CONDITION.replace("<Compare","<Default>"+DRAW+"</Default><Compare",1))))
    def test_duplicate_default(self):
        with self.assertRaisesRegex(ValueError,"Default must"):M.verify_structure(M.parse_xml(xml(CONDITION.replace("</Condition>","<Default>"+DRAW+"</Default><Default>"+DRAW+"</Default></Condition>"))))
    def test_invalid_expression_reference(self):
        with self.assertRaisesRegex(ValueError,"Undefined Compare"):M.verify_structure(M.parse_xml(xml(CONDITION.replace('expression="yes"','expression="missing"'))))
    def test_orphan_compare(self):
        with self.assertRaisesRegex(ValueError,"Orphan Compare"):M.verify_structure(M.parse_xml(xml("<Compare>"+DRAW+"</Compare>")))
    def test_dupe_json(self):
        with self.assertRaisesRegex(ValueError,"Duplicate JSON"):M.parse_json(b'{"face":"a","face":"b"}')
    def test_nonfinite_json(self):
        with self.assertRaisesRegex(ValueError,"Nonfinite"):M.parse_json(b'{"size":Infinity}')
    def test_entity(self):
        with self.assertRaisesRegex(ValueError,"DTD/entity"):M.parse_xml(b'<!DOCTYPE WatchFace [<!ENTITY ext SYSTEM "file:///etc/passwd">]>'+xml())
    def test_traversal(self):
        for p in ("/absolute","../escape","a/../b","a//b","a/./b","a\\b"):
            with self.subTest(p=p),self.assertRaises(ValueError):M.safe_path(p)
    def test_zip_duplicates_and_case_collision(self):
        for n in ("x","X"):
            raw=io.BytesIO()
            with warnings.catch_warnings(),zipfile.ZipFile(raw,"w") as z:
                warnings.simplefilter("ignore")
                z.writestr("x","a");z.writestr(n,"b")
            with zipfile.ZipFile(io.BytesIO(raw.getvalue())) as z,self.assertRaisesRegex(ValueError,"Duplicate"):
                M.zip_inventory(z,64,128)
    def test_zip_oversize(self):
        with zipfile.ZipFile(io.BytesIO(archive({"file":b"012345"}))) as z,self.assertRaisesRegex(ValueError,"Unsafe ZIP entry"):
            M.zip_inventory(z,4,100)

class EditorTest(unittest.TestCase):
    def setUp(self):
        self.root=M.parse_xml(b'''<WatchFace width="100" height="100"><UserConfigurations>
        <ColorConfiguration id="palette" defaultValue="a"><ColorOption id="a" colors="#000000 #FFFFFF"/><ColorOption id="b" colors="#121212 #ABABAB"/></ColorConfiguration>
        </UserConfigurations><Scene><ComplicationSlot slotId="1" x="2" y="3" width="4" height="5" supportedTypes="SHORT_TEXT EMPTY">
        <BoundingBox x="0" y="0" width="4" height="5"/><DefaultProviderPolicy defaultSystemProvider="EMPTY" defaultSystemProviderType="EMPTY"/>
        </ComplicationSlot></Scene></WatchFace>''')
        self.setting={"id":"palette","type":"ColorConfiguration","default":"a","options":[{"id":"a","colors":"#000000 #FFFFFF"},{"id":"b","colors":"#121212 #ABABAB"}]}
        self.slot={"slot_id":"1","supported_types":["SHORT_TEXT","EMPTY"],"geometry":{"x":"2","y":"3","width":"4","height":"5"},
                   "bounds":{"type":"BoundingBox","x":"0","y":"0","width":"4","height":"5"},
                   "default_policy":{"defaultSystemProvider":"EMPTY","defaultSystemProviderType":"EMPTY"}}
    def verify(self,root=None):
        rows={"settings":[copy.deepcopy(self.setting)],"complication_slots":[copy.deepcopy(self.slot)]}
        return M.verify_editor(self.root if root is None else root,{"editor":rows},copy.deepcopy(rows),{"slots":copy.deepcopy(rows["complication_slots"])})
    def test_editor_agrees(self):self.assertEqual((1,2,1),self.verify())
    def test_native_flavor_resolves_exact_resource_label(self):
        f=ET.fromstring('<Flavors defaultValue="blue"><Flavor id="blue" displayName="palette_blue"><Configuration id="palette" optionId="b"/></Flavor></Flavors>')
        self.root.find("UserConfigurations").append(f)
        rows={"settings":[self.setting],"complication_slots":[self.slot],
              "flavors":{"default":"blue","options":[{"id":"blue","label":"Blue","configurations":{"palette":"b"}}]}}
        args=(self.root,{"editor":rows},copy.deepcopy(rows),{"slots":[self.slot]})
        self.assertEqual((1,2,1),M.verify_editor(*args,{"palette_blue":"Blue"}))
        with self.assertRaisesRegex(ValueError,"Flavor metadata mismatch"):
            M.verify_editor(*args,{"palette_blue":"Wrong"})

    def test_native_flavors_are_presets_not_duplicate_slots(self):
        f=ET.fromstring("""<Flavors defaultValue="blue"><Flavor id="blue" displayName="Blue">
            <Configuration id="palette" optionId="b"/>
            <ComplicationSlot slotId="1"><DefaultProviderPolicy defaultSystemProvider="DATE" defaultSystemProviderType="SHORT_TEXT"/></ComplicationSlot>
            </Flavor><Flavor id="dark" displayName="Dark"><Configuration id="palette" optionId="a"/></Flavor></Flavors>""")
        self.root.find("UserConfigurations").append(f)
        flavors={"default":"blue","options":[
            {"id":"blue","label":"Blue","configurations":{"palette":"b"}},
            {"id":"dark","label":"Dark","configurations":{"palette":"a"}}]}
        rows={"settings":[self.setting],"complication_slots":[self.slot],"flavors":flavors}
        def run(root=self.root, metadata=rows, editor=copy.deepcopy(rows)):
            return M.verify_editor(root,{"editor":metadata},editor,{"slots":[self.slot]})
        self.assertEqual((1,2,1),run())
        for mutation in (
            lambda root:root.find("./UserConfigurations/Flavors").set("defaultValue","missing"),
            lambda root:root.find("./UserConfigurations/Flavors/Flavor/Configuration").set("optionId","missing"),
            lambda root:root.find("./UserConfigurations/Flavors/Flavor/ComplicationSlot").set("slotId","42"),
            lambda root:root.find("./UserConfigurations/Flavors/Flavor/ComplicationSlot/DefaultProviderPolicy").set("defaultSystemProviderType","LONG_TEXT"),
        ):
            bad=copy.deepcopy(self.root);mutation(bad)
            with self.assertRaises(ValueError):run(root=bad)
        stale=copy.deepcopy(rows);stale["flavors"]["options"][0]["label"]="Old label"
        with self.assertRaisesRegex(ValueError,"Flavor metadata"):
            run(editor=stale)

    def test_stale_palette_color(self):
        self.setting["options"][0]["colors"]="#000000 #000000"
        with self.assertRaisesRegex(ValueError,"palette mismatch"):self.verify()
    def test_stale_default(self):
        self.setting["default"]="b"
        with self.assertRaisesRegex(ValueError,"type/default"):self.verify()
    def test_stale_provider_bounds(self):
        self.slot["bounds"]["width"]="9"
        with self.assertRaisesRegex(ValueError,"clickable bounds"):self.verify()
    def test_stale_provider_types(self):
        self.slot["supported_types"]=["RANGED_VALUE"]
        with self.assertRaisesRegex(ValueError,"provider types"):self.verify()
    def test_stale_provider_default(self):
        self.slot["default_policy"]["defaultSystemProvider"]="WATCH_BATTERY"
        with self.assertRaisesRegex(ValueError,"provider default"):self.verify()

class SignedRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp=tempfile.TemporaryDirectory(prefix="catalogue-regression-test-")
        cls.root=Path(cls.temp.name)
        def key(n):
            priv=cls.root/(n+".pem");pub=cls.root/(n+".der")
            subprocess.run(["openssl","ecparam","-name","prime256v1","-genkey","-noout","-out",str(priv)],check=True,capture_output=True)
            subprocess.run(["openssl","pkey","-in",str(priv),"-pubout","-outform","DER","-out",str(pub)],check=True,capture_output=True)
            return priv,pub
        cls.priv,cls.pub=key("test");_,cls.wrong=key("wrong")
        # Use actual pixel data, not a fake PNG extension.
        from PIL import Image
        out=io.BytesIO();image=Image.new("RGBA",(2,2),(1,2,3,255));image.save(out,format="PNG")
        cls.png=out.getvalue();cls.rgba=M.sha(image.tobytes())
        out.seek(0);out.truncate();Image.new("RGBA",(2,2),(255,1,2,255)).save(out,format="PNG")
        cls.alternate=out.getvalue()
        manifest=b'<manifest package="org.example.face"/>'
        cls.src={"example":{"manifest":manifest,"watchface":xml(),"info":{"package_id":"org.example.face","declared_wff":4},
               "assets":{"res/drawable-nodpi/preview.png":{"width":2,"height":2,"rgba_sha256":cls.rgba}},
               "versions":[{"wff_version":4,"status":"verified_exact","diagnostics":[]}],
               "licenses":{"assets/licenses/CREDITS-ORIGINAL.md":b"original author"}}}
    @classmethod
    def tearDownClass(cls):cls.temp.cleanup()
    def objects(self,preview=None,bundle_preview=None,watchface=None,credits=None):
        s=self.src["example"];preview=self.png if preview is None else preview
        b={"AndroidManifest.xml":s["manifest"],"res/raw/watchface.xml":s["watchface"] if watchface is None else watchface,
           "res/drawable-nodpi/preview.png":self.png if bundle_preview is None else bundle_preview,
           "assets/licenses/CREDITS-ORIGINAL.md":s["licenses"]["assets/licenses/CREDITS-ORIGINAL.md"] if credits is None else credits}
        raw=archive(b)
        face={"id":"example",**s["info"],"watchface_sha256":M.sha(b["res/raw/watchface.xml"]),"manifest_sha256":M.sha(s["manifest"]),
              "compatibility":[M.normalized_profile(v) for v in s["versions"]],
              "bundle":{"path":"bundles/example.zip","bytes":len(raw),"sha256":M.sha(raw),"entries":len(b),"uncompressed_bytes":sum(map(len,b.values()))},
              "preview":{"path":"previews/example.png","bytes":len(preview),"sha256":M.sha(preview)}}
        idx=encode({"faces":[face]})
        return {"index.json":idx,"index.sha256":f"{M.sha(idx)}  index.json\n".encode(),"faces.tsv":b"example|test\n",
                "bundles/example.zip":raw,"previews/example.png":preview}
    def write(self,obj,revision=9,mutate=False):
        inv=(f"WHC1 {revision}\n"+"".join(f"{M.sha(v)} {k}\n" for k,v in sorted(obj.items()))).encode()
        sig=subprocess.run(["openssl","dgst","-sha256","-sign",str(self.priv)],input=inv,check=True,capture_output=True).stdout
        data=dict(obj)
        if mutate:data["faces.tsv"]=b"tampered|test\n"
        data.update(WHC1=inv,**{"signature.der":sig})
        path=self.root/"test.whc";path.write_bytes(archive(data));return path
    def audit(self,obj,revision=9,key=None,minimum=9,mutate=False):
        a=M.Audit()
        a.check("signed",lambda:M.signed_audit(self.write(obj,revision,mutate),key or self.pub,minimum,self.src,a))
        return a
    def test_exact_signed(self):
        a=self.audit(self.objects());self.assertEqual([],a.findings);self.assertEqual(1,a.stats["signed_faces"])
    def test_valid_signature_stale_editorial_metadata(self):
        style=b"WHS1\nfuture\tVGVzdA\tVGVzdA\tVGVzdA\texample\n"
        description=b"WHD1\nexample\tQXV0aG9yZWQgZGVzY3JpcHRpb24\n"
        for name,changed in [("styles.tsv",style.replace(b"future",b"wrong")),
                             ("descriptions.tsv",description.replace(b"QXV0",b"VGVu"))]:
            obj=self.objects();obj.update({"styles.tsv":style,"descriptions.tsv":description});obj[name]=changed
            a=M.Audit();a.styles_wire=style;a.descriptions_wire=description
            a.check("signed",lambda:M.signed_audit(self.write(obj),self.pub,9,self.src,a))
            self.assertRejected(a,"Stale or missing signed "+name)
    def assertRejected(self,a,text):
        self.assertTrue(any(x["severity"]=="ERROR" and text in x["message"] for x in a.findings),a.findings)
    def test_wrong_key(self):self.assertRejected(self.audit(self.objects(),key=self.wrong),"signature rejected")
    def test_rollback(self):self.assertRejected(self.audit(self.objects(),revision=8),"rollback")
    def test_signed_tamper(self):self.assertRejected(self.audit(self.objects(),mutate=True),"digest mismatch")
    def test_valid_signature_wrong_preview(self):self.assertRejected(self.audit(self.objects(preview=self.alternate)),"Stale catalogue preview")
    def test_valid_signature_both_previews_replaced(self):
        self.assertRejected(self.audit(self.objects(preview=self.alternate,bundle_preview=self.alternate)),"Generated RGBA")
    def test_valid_signature_stale_xml(self):self.assertRejected(self.audit(self.objects(watchface=xml(DRAW))),"Stale signed XML")
    def test_valid_signature_missing_credits(self):self.assertRejected(self.audit(self.objects(credits=b"replaced author")),"modified original notice/license")
    def test_valid_signature_compatibility_mismatch(self):
        obj=self.objects();doc=json.loads(obj["index.json"]);doc["faces"][0]["compatibility"][0]["status"]="unsupported"
        obj["index.json"]=encode(doc);obj["index.sha256"]=f'{M.sha(obj["index.json"])}  index.json\n'.encode()
        self.assertRejected(self.audit(obj),"Stale signed compatibility")
    def test_valid_signature_orphan_preview(self):
        obj=self.objects();obj["previews/orphan.png"]=self.png
        self.assertRejected(self.audit(obj),"Orphan/missing catalogue previews")

class TuckProofTest(unittest.TestCase):
    def test_wire_mapping(self):
        d="a"*64;e="b"*64;r="c"*64
        data=f"TUCK1\nexample\tres/drawable-nodpi/art.png\tres/drawable-nodpi/art.webp\t{d}\t{e}\t100\t80\t{r}\n".encode()
        rows=M.tuck_proof(data,{"example"})
        self.assertEqual("res/drawable-nodpi/art.webp",rows[("example","res/drawable-nodpi/art.png")]["output"])
        for bad in (data.replace(b"100\t80",b"80\t100"),data.replace(b"art.webp",b"other.webp"),data.replace(b"art.png",b"preview.png"),data+data.splitlines()[1]+b"\n"):
            with self.assertRaises(ValueError):M.tuck_proof(bad,{"example"})
    def test_unknown_face(self):
        d="a"*64;e="b"*64;r="c"*64
        with self.assertRaises(ValueError):M.tuck_proof(f"TUCK1\nunknown\tres/drawable-nodpi/a.png\tres/drawable-nodpi/a.webp\t{d}\t{e}\t100\t80\t{r}\n".encode(),{"example"})

class ProfileMatrixTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(prefix="profile-gate-test-")
        self.root=Path(self.tmp.name)
        profile_spec=importlib.util.spec_from_file_location("profile_regression",Path(__file__).with_name("profile-regression.py"))
        self.profile=importlib.util.module_from_spec(profile_spec);profile_spec.loader.exec_module(self.profile)
        self.catalogue=self.root/"catalogue"; self.lowered=self.root/"lowered"
        self.src=self.catalogue/"Wear-Collection-Source"
        self.directory=self.src/"Example";(self.directory/"res/raw").mkdir(parents=True)
        self.authored=xml()
        (self.directory/"res/raw/watchface.xml").write_bytes(self.authored)
        (self.src/"catalog.json").write_bytes(encode({"faces":[{"id":"example","metadata":"Example/face.json"}]}))
        (self.catalogue/"publisher").mkdir();(self.lowered/"Example").mkdir(parents=True)
        self.compat=self.catalogue/"publisher/compatibility.json"
        self.matrix=self.lowered/"lowering.json"
        self.report={"faces":[{"id":"example","source_sha256":M.sha(self.authored),"versions":[]}]}
        self.rows=[]
        for v,api in M.VERSIONS.items():
            ok=v>=4
            row={"id":"example","face":"Example","wff_version":v,"api_level":api,"source_sha256":M.sha(self.authored),
                 "lowered":ok,"exact":ok,"output_sha256":M.sha(self.authored) if ok else None}
            version={"wff_version":v,"api_level":api,"status":"verified_exact" if ok else "unsupported"}
            if ok:
                (self.lowered/f"Example/v{v}.xml").write_bytes(self.authored);version["output_sha256"]=M.sha(self.authored)
            self.rows.append(row);self.report["faces"][0]["versions"].append(version)
    def tearDown(self):self.tmp.cleanup()
    def run_gate(self):
        self.compat.write_bytes(encode(self.report));self.matrix.write_bytes(encode(self.rows))
        return self.profile.gate(self.catalogue,self.lowered)
    def test_complete_matrix(self):self.assertEqual(2,len(self.run_gate().splitlines()))
    def test_missing_profile_row(self):
        self.rows.pop()
        with self.assertRaisesRegex(ValueError,"Missing/duplicate"):self.run_gate()
    def test_changed_source(self):
        (self.directory/"res/raw/watchface.xml").write_bytes(xml(DRAW))
        with self.assertRaisesRegex(ValueError,"Matrix inputs stale"):self.run_gate()
    def test_changed_output(self):
        (self.lowered/"Example/v4.xml").write_bytes(xml(DRAW))
        with self.assertRaisesRegex(ValueError,"output|bytes differ"):self.run_gate()
    def test_false_available_label(self):
        self.report["faces"][0]["versions"][0]["status"]="verified_exact"
        with self.assertRaisesRegex(ValueError,"advertised as available"):self.run_gate()
    def test_false_exact_label(self):
        self.report["faces"][0]["versions"][2]["status"]="verified_degraded"
        with self.assertRaisesRegex(ValueError,"Exact/degraded"):self.run_gate()

if __name__=="__main__":unittest.main(verbosity=2)
