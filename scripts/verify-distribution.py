#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Verify exact final phone/companion APKs and bound signed catalogue bytes."""
import argparse,hashlib,json,re,subprocess,zipfile
from pathlib import Path
def sha(path):
 with path.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def invoke(args):
 p=subprocess.run([str(v) for v in args],capture_output=True,text=True,timeout=120)
 if p.returncode:raise ValueError(f'{Path(str(args[0])).name} failed: {(p.stdout+p.stderr)[-1000:]}')
 return p.stdout+p.stderr
def one(apk,tools,expected_code,expected_version,catalogue=None,revision=None):
 cert=invoke([tools/'apksigner','verify','--verbose','--print-certs',apk])
 hashes=sorted(set(re.findall(r'(?:Signer #\d+ |V[0-9.]+ Signer: )certificate SHA-256 digest: ([0-9a-f]{64})',cert)))
 if len(hashes)!=1 or 'Number of signers: 1' not in cert:raise ValueError('Expected one verified signing certificate')
 invoke([tools/'zipalign','-c','-P','16','4',apk])
 raw=invoke([tools/'aapt2','dump','badging',apk])
 package=re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'",raw,re.M)
 if not package or package.groups()!=('studio.sysrv.wearhyst',str(expected_code),expected_version):raise ValueError('Unexpected APK identity')
 with zipfile.ZipFile(apk) as z:
  names=z.namelist()
  if len(set(names))!=len(names) or any(n.startswith('/') or '..' in Path(n).parts for n in names):raise ValueError('Unsafe archive entries')
  if not any(n.endswith('.dex') for n in names):raise ValueError('Missing application code')
  if any(n.lower().endswith(('.p12','.pem','.jks','.keystore')) or 'owner-password' in n.lower() for n in names):raise ValueError('Private key artifact inside APK')
  if catalogue is not None:
   with z.open('assets/catalogue.whc') as whc:embedded=hashlib.file_digest(whc,'sha256').hexdigest()
   if embedded!=sha(catalogue):raise ValueError('Phone contains a different catalogue')
   if z.read('assets/catalogue-revision.txt').strip()!=str(revision).encode():raise ValueError('Unexpected bundled revision')
  elif {'assets/catalogue.whc','assets/catalogue-revision.txt'} & set(names):
   raise ValueError('Online-only or companion APK unexpectedly contains bundled catalogue assets')
 return {'apk':apk.name,'bytes':apk.stat().st_size,'sha256':sha(apk),'certificate_sha256':hashes[0],'version_code':expected_code,'version_name':expected_version,'catalogue_sha256':sha(catalogue) if catalogue else None}
def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('phone',type=Path);p.add_argument('watch',type=Path);p.add_argument('catalogue',type=Path);p.add_argument('tools',type=Path);p.add_argument('--certificate',required=True);p.add_argument('--report',type=Path,required=True);p.add_argument('--phone-code',type=int,default=107);p.add_argument('--phone-version',default='1.1.5');p.add_argument('--watch-code',type=int,default=106);p.add_argument('--watch-version',default='1.0.5');p.add_argument('--revision',type=int,default=8)
 p.add_argument('--online-only',action='store_true',help='Require no bundled catalogue; pass - as the catalogue argument')
 a=p.parse_args()
 if a.online_only:
  if str(a.catalogue)!='-':p.error('--online-only requires - in place of catalogue')
  catalogue=None
 elif str(a.catalogue)=='-':
  p.error('Require the exact bundled catalogue unless --online-only is specified')
 else:catalogue=a.catalogue
 rows=[one(a.phone,a.tools,a.phone_code,a.phone_version,catalogue,a.revision),one(a.watch,a.tools,a.watch_code,a.watch_version)]
 if any(x['certificate_sha256']!=a.certificate.lower() for x in rows):raise ValueError('APK signing certificate does not match expected original certificate')
 with a.report.open('x') as f:json.dump({'status':'PASS','apks':rows},f,indent=2);f.write('\n')
 print('PASS: both signed APKs, identities, 16 KiB alignment and '+('no bundled catalogue' if a.online_only else 'exact phone catalogue'))
if __name__=='__main__':main()
