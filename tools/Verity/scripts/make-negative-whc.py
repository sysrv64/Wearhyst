#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Create a TEST-ONLY signed catalogue with stale preview. Ephemeral key; no owner material."""
import argparse,hashlib,json,subprocess,tempfile,zipfile
from pathlib import Path
from PIL import Image
from io import BytesIO
def sha(data):return hashlib.sha256(data).hexdigest()
p=argparse.ArgumentParser();p.add_argument('input',type=Path);p.add_argument('output',type=Path);p.add_argument('public_key',type=Path);p.add_argument('--target',default='turnpoint');p.add_argument('--other',default='loupe');a=p.parse_args()
assert a.input.is_file() and a.input.stat().st_size<=201326592 and not a.output.exists() and not a.public_key.exists()
with zipfile.ZipFile(a.input) as src:
 names=src.namelist();assert len(names)==len(set(names))<=4096
 files={n:src.read(n) for n in names if n not in ('WHC1','signature.der')}
 rev=src.read('WHC1').decode().splitlines()[0]
idx=json.loads(files['index.json']);target=next(x for x in idx['faces'] if x['id']==a.target);other=next(x for x in idx['faces'] if x['id']==a.other)
prev=target['preview'];new=files[other['preview']['path']];assert new!=files[prev['path']]
with Image.open(BytesIO(new)) as im:w,h=im.size
files[prev['path']]=new;prev.update(sha256=sha(new),bytes=len(new),width=w,height=h)
files['index.json']=(json.dumps(idx,ensure_ascii=False,sort_keys=True,separators=(',',':'))+'\n').encode()
files['index.sha256']=(sha(files['index.json'])+'  index.json\n').encode()
inventory=(rev+'\n'+''.join(sha(data)+' '+n+'\n' for n,data in sorted(files.items()))).encode()
with tempfile.TemporaryDirectory() as td:
 key=Path(td)/'TEST.pem'
 subprocess.run(['openssl','genpkey','-algorithm','EC','-pkeyopt','ec_paramgen_curve:P-256','-out',str(key)],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
 pub=subprocess.run(['openssl','pkey','-in',str(key),'-pubout','-outform','DER'],check=True,stdout=subprocess.PIPE).stdout
 sig=subprocess.run(['openssl','dgst','-sha256','-sign',str(key)],input=inventory,check=True,stdout=subprocess.PIPE).stdout
 a.public_key.write_bytes(pub)
 with zipfile.ZipFile(a.output,'x',zipfile.ZIP_STORED,allowZip64=False) as dst:
  for n,data in files.items():dst.writestr(n,data)
  dst.writestr('WHC1',inventory);dst.writestr('signature.der',sig)
print('Created TEST ONLY signed stale-preview fixture; ephemeral private key destroyed.')
