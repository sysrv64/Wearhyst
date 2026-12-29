#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Determinism and fail-closed publisher tests using an actual face fixture."""
from pathlib import Path
import sys,tempfile,shutil,json,hashlib,zipfile
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from publish_catalogue import publish, canonical, sha, PROFILE_SOURCE, PROFILE_ASSET

source=Path(sys.argv[1]).resolve()
catalogue=json.loads((source/'catalog.json').read_text())
item=next(x for x in catalogue['faces'] if x['id']=='daylight')
face_name=Path(item['metadata']).parent
with tempfile.TemporaryDirectory(prefix='catalogue-publisher-test-') as tmp:
 root=Path(tmp);stable=root/'source';stable.mkdir()
 face=stable/face_name
 shutil.copytree(source/face_name,face,ignore=shutil.ignore_patterns('__pycache__','node_modules','previews','*.apk','*.log'))
 (stable/'catalog.json').write_bytes(canonical({'schema_version':1,'faces':[item]}))
 source_sha=sha((face/'res/raw/watchface.xml').read_bytes())
 profile=face/PROFILE_SOURCE
 assert profile.is_file(), 'Use the generated Daylight face with its source-bound FastWWF profile'
 report=root/'compat.json'
 compat={'schema':1,'faces':[{'id':'daylight','source_sha256':source_sha,'versions':[
  {'wff_version':4,'api_level':36,'status':'verified_exact','reason':'Synthetic test evidence only','output_sha256':'0'*64},
  {'wff_version':2,'api_level':34,'status':'unsupported','reason':'Synthetic test status only'}]}]}
 report.write_bytes(canonical(compat))
 a=root/'a';b=root/'b';assert publish(stable,a,report)==publish(stable,b,report)
 def inventory(d):return {p.relative_to(d).as_posix():sha(p.read_bytes()) for p in d.rglob('*') if p.is_file()}
 assert inventory(a)==inventory(b)
 index=json.loads((a/'index.json').read_text());entry=index['faces'][0]
 assert entry['watchface_sha256']==source_sha and len(entry['compatibility'])==2
 with zipfile.ZipFile(a/entry['bundle']['path']) as z:
  assert z.namelist()==sorted(z.namelist())
  assert z.read(PROFILE_ASSET)==profile.read_bytes()
  assert all(n=='AndroidManifest.xml' or n.startswith(('res/','assets/')) for n in z.namelist())
  assert not any(n.endswith(('.apk','.dex','.so')) for n in z.namelist())
 print('PASS deterministic profile-aware publication and source-bound compatibility')
 counter=0
 def reject(label,report_path=report):
  global counter
  counter+=1;out=root/f'bad-{counter}'
  try:publish(stable,out,report_path)
  except (OSError,ValueError,KeyError,TypeError):pass
  else:raise AssertionError('Published malformed source: '+label)
  assert not out.exists()
  print('PASS reject',label)
 original_profile=profile.read_bytes()
 profile.write_bytes(original_profile.replace(source_sha.encode(),b'9'*64,1));reject('stale profile');profile.write_bytes(original_profile)
 profile.write_bytes(original_profile.split(b'\n',1)[0]+b'\nZ\tunknown\n');reject('invalid operation');profile.write_bytes(original_profile)
 reserved=face/PROFILE_ASSET;reserved.write_bytes(original_profile);reject('reserved raw asset impersonation');reserved.unlink()
 report.write_bytes(canonical({**compat,'faces':[{**compat['faces'][0],'source_sha256':'f'*64}]}));reject('stale compatibility');report.write_bytes(canonical(compat))
 link=face/'assets/licenses/sym.txt';link.symlink_to(face/'assets/licenses/GPL-3.0.txt');reject('symlink');link.unlink()
 license=face/'assets/licenses/GPL-3.0.txt';legal=license.read_bytes();license.unlink();reject('missing GPL terms');license.write_bytes(legal)
 manifest=face/'AndroidManifest.xml';m=manifest.read_bytes();manifest.write_bytes(m.replace(b'hasCode="false"',b'hasCode="true"'));reject('executable manifest');manifest.write_bytes(m)
 original=profile.read_bytes();profile.write_bytes(original+b'X'*(4*1024*1024));reject('oversized profile');profile.write_bytes(original)
 catalog=stable/'catalog.json';c=catalog.read_bytes();catalog.write_bytes(c.replace(b'"schema_version":1',b'"schema_version":1,"schema_version":1'));reject('duplicate JSON key');catalog.write_bytes(c)
 try:publish(stable,a,report)
 except ValueError:pass
 else:raise AssertionError('Overwrote existing publication')
 assert inventory(a)==inventory(b)
 print('PASS no overwrite; publisher tests passed.')
