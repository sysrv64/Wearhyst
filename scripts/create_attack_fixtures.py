#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Create synthetic, correctly re-hashed malicious bundles and indices for tests."""
from pathlib import Path
import sys,json,copy,hashlib,zipfile,stat,struct,zlib,warnings,base64
from io import BytesIO
PUB=Path(sys.argv[1]);OUT=Path(sys.argv[2]);OUT.mkdir(parents=True,exist_ok=False)
index=json.loads((PUB/'index.json').read_text());base=next(x for x in index['faces'] if x['id']=='daylight')
base_index={'schema':1,'format':'wearos-catalogue-raw-v1','faces':[base]}
zip_bytes=(PUB/base['bundle']['path']).read_bytes()
preview=(PUB/base['preview']['path']).read_bytes()
with zipfile.ZipFile(BytesIO(zip_bytes)) as z:files={n:z.read(n) for n in z.namelist()}
def sha(x):return hashlib.sha256(x).hexdigest()
def canonical(o):return (json.dumps(o,sort_keys=True,separators=(',',':'),ensure_ascii=False)+'\n').encode()
def encode(entries,symlink=None):
 buffer=BytesIO()
 with warnings.catch_warnings():
  warnings.simplefilter('ignore',UserWarning)
  with zipfile.ZipFile(buffer,'w',compression=zipfile.ZIP_DEFLATED,compresslevel=9,allowZip64=False) as z:
   for name,data in sorted(entries,key=lambda x:x[0]):
    inf=zipfile.ZipInfo(name,(1980,1,1,0,0,0));inf.create_system=3;inf.create_version=20;inf.extract_version=20
    inf.external_attr=((stat.S_IFLNK|0o777) if name==symlink else (stat.S_IFREG|0o644))<<16
    z.writestr(inf,data,compress_type=zipfile.ZIP_DEFLATED,compresslevel=9)
 return buffer.getvalue()
def fixture(name,index_bytes,data=None,art=None):
 d=OUT/name;d.mkdir();(d/'index.json').write_bytes(index_bytes)
 if data is not None:
  p=d/base['bundle']['path'];p.parent.mkdir();p.write_bytes(data)
 if art is not None:
  p=d/base['preview']['path'];p.parent.mkdir();p.write_bytes(art)
def idx(data,entries=None,uncompressed=None,manifest=None,art=None):
 v=copy.deepcopy(base_index);f=v['faces'][0];b=f['bundle']
 b.update(bytes=len(data),sha256=sha(data))
 if entries is not None:b['entries']=entries
 if uncompressed is not None:b['uncompressed_bytes']=uncompressed
 if manifest is not None:f['manifest_sha256']=sha(manifest)
 if art is not None:f['preview'].update(bytes=len(art),sha256=sha(art))
 return v
def mutated(name,mut):
 b=bytearray(zip_bytes);mut(b);data=bytes(b)
 fixture(name,canonical(idx(data)),data)
def cd(b):return struct.unpack_from('<I',b,len(b)-22+16)[0]
def name_len(b,o):return struct.unpack_from('<H',b,o+28)[0]
def added(name,extra,symlink=None):
 entries=(list({**files,**dict(extra)}.items()) if name.startswith('profile-') else list(files.items())+extra);data=encode(entries,symlink)
 fixture(name,canonical(idx(data,len(entries),sum(len(x[1]) for x in entries))),data)
added('zip-traversal',[('res/raw/../evil.txt',b'evil')])
added('zip-absolute',[('/res/raw/evil.txt',b'evil')])
added('zip-backslash',[('res\\raw\\evil.txt',b'evil')])
added('zip-symlink',[('assets/licenses/link.txt',b'/etc/passwd')],symlink='assets/licenses/link.txt')
added('zip-executable-path',[('classes.dex',b'dex\n035\x00')])
added('zip-duplicate',[(next(iter(files)),next(iter(files.values())))])
added('zip-case-collision',[('assets/licenses/Same.txt',b'a'),('assets/licenses/same.txt',b'b')])
added('zip-file-directory-collision',[('assets/licenses/conflict.txt',b'a'),('assets/licenses/conflict.txt/child.md',b'b')])
mutated('zip-local-central-name-mismatch',lambda b:b.__setitem__(30,ord('X')))
mutated('zip-overlapping-local-offset',lambda b:struct.pack_into('<I',b,cd(b)+46+name_len(b,cd(b))+42,0))
mutated('zip-central-oversized-entry',lambda b:struct.pack_into('<I',b,cd(b)+24,17*1024*1024))
mutated('zip-central-crc-mismatch',lambda b:struct.pack_into('<I',b,cd(b)+16,0))
def corrupt_data(b):
 n=struct.unpack_from('<H',b,26)[0];p=30+n;b[p]^=0xff
mutated('zip-corrupt-deflate',corrupt_data)
mutated('zip-hidden-trailing-byte',lambda b:b.extend(b'X'))
mutated('zip-encrypted',lambda b:(struct.pack_into('<H',b,6,1),struct.pack_into('<H',b,cd(b)+8,1)))
mutated('zip-directory-mode',lambda b:struct.pack_into('<I',b,cd(b)+38,0x41ed0010))
mutated('zip-multidisk',lambda b:struct.pack_into('<H',b,len(b)-22+4,1))
mutated('zip-extra-field',lambda b:struct.pack_into('<H',b,cd(b)+30,1))
for name,manifest in [
 ('manifest-code',files['AndroidManifest.xml'].replace(b'hasCode="false"',b'hasCode="true"')),
 ('manifest-xxe',b'<!DOCTYPE manifest [<!ENTITY secret SYSTEM "file:///etc/passwd">]>\n'+files['AndroidManifest.xml']),
 ('manifest-wrong-package',files['AndroidManifest.xml'].replace(base['package_id'].encode(),b'bad.actor.app'))]:
 entries={**files,'AndroidManifest.xml':manifest};data=encode(list(entries.items()))
 fixture(name,canonical(idx(data,len(entries),sum(map(len,entries.values())),manifest=manifest)),data)
# PNG with valid cryptographic file hash, but malformed decoder-facing geometry.
bomb=bytearray(preview);struct.pack_into('>I',bomb,16,100000);struct.pack_into('>I',bomb,29,zlib.crc32(bomb[12:29])&0xffffffff)
fixture('preview-dimension-bomb',canonical(idx(zip_bytes,art=bytes(bomb))),art=bytes(bomb))
png_bad=bytearray(preview);png_bad[-1]^=1
fixture('preview-crc',canonical(idx(zip_bytes,art=bytes(png_bad))),art=bytes(png_bad))
def index_mut(name,fn):
 i=copy.deepcopy(base_index);fn(i);fixture('index-'+name,canonical(i))
index_mut('url',lambda i:i['faces'][0]['bundle'].update(path='https://evil.invalid/a.zip'))
index_mut('zip-slip',lambda i:i['faces'][0]['bundle'].update(path='bundles/../a.zip'))
index_mut('duplicate-id',lambda i:i['faces'].append(i['faces'][0]))
index_mut('unknown-field',lambda i:i['faces'][0].update(untrusted_extra=True))
index_mut('wrong-format',lambda i:i.update(format='unrecognized'))
index_mut('oversized-preview',lambda i:i['faces'][0]['preview'].update(width=2049))
index_mut('oversized-bundle',lambda i:i['faces'][0]['bundle'].update(bytes=33*1024*1024))
index_mut('float',lambda i:i['faces'][0].update(version_code=1.25))
index_mut('bad-status',lambda i:i['faces'][0].update(compatibility=[dict(wff_version=4,api_level=36,status='magic_verified',reason='invalid')]))
index_mut('verified-without-digest',lambda i:i['faces'][0].update(compatibility=[dict(wff_version=4,api_level=36,status='verified_exact',reason='unfounded')]))
fixture('index-duplicate-key',canonical(base_index).replace(b'"schema":1',b'"schema":1,"schema":1'))
fixture('index-unpaired-surrogate',canonical(base_index).replace(b'"Daylight"',b'"\\uD800"'))
fixture('index-invalid-utf8',canonical(base_index).replace(b'"Daylight"',b'"\xff"'))
i=copy.deepcopy(base_index)
i['faces'][0]['compatibility']=[
 dict(wff_version=2,api_level=34,status='unsupported',reason='synthetic test only'),
 dict(wff_version=3,api_level=35,status='verified_degraded',reason='synthetic degradation test only',output_sha256='0'*64),
 dict(wff_version=4,api_level=36,status='verified_exact',reason='synthetic exact test only',output_sha256='1'*64),
 dict(wff_version=5,api_level=37,status='unverified',reason='synthetic absence test only')]
fixture('compatibility',canonical(i))
header=f'FASTWWF_PROFILE\t1\t{base["watchface_sha256"]}\t'+base64.b64encode(b"Synthetic transport only").decode()
rule=f'R\tfoo\t{"0"*64}\tMQ==\n'
valid=(header+'\n'+rule).encode()
# This is only a transport fixture, not a mathematically validated lowering.
added('profile-valid',[('assets/fastwwf-profile.tsv',valid)])
added('profile-stale',[('assets/fastwwf-profile.tsv',valid.replace(base['watchface_sha256'].encode(),b'9'*64))])
added('profile-invalid-name',[('assets/fastwwf-profile.tsv',(header.rsplit('\t',1)[0]+'\t***\n'+rule).encode())])
added('profile-empty',[('assets/fastwwf-profile.tsv',(header+'\n').encode())])
added('profile-invalid-operation',[('assets/fastwwf-profile.tsv',(header+'\nZ\tfoo\n').encode())])
added('profile-oversized',[('assets/fastwwf-profile.tsv',valid+b'x'*(4*1024*1024))])
print('Created',len(list(OUT.iterdir())),'synthetic adversarial/availability fixtures.')
