#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Download only the pinned host verification compiler and Google WFF validator."""
import argparse,hashlib,subprocess
from pathlib import Path
KOTLIN={
'kotlin-compiler-embeddable.jar':('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.5.0','16f389272d6bfd2a02dde9b2f5b99048de8a55ffa03877accb45ec46fba15b81'),
'kotlin-build-tools-api.jar':('org.jetbrains.kotlin','kotlin-build-tools-api','2.5.0','68077e48da6fe8ebcaf03371eb7e0b0103e75256e8a37f57b60fd8e48d3e6b7a'),
'kotlin-stdlib.jar':('org.jetbrains.kotlin','kotlin-stdlib','2.5.0','6163cdd7e635d01bf9f0329f9b4e7f67bb46454497c235e82d129fee470183a7'),
'kotlin-reflect.jar':('org.jetbrains.kotlin','kotlin-reflect','1.6.10','3277ac102ae17aad10a55abec75ff5696c8d109790396434b496e75087854203'),
'kotlin-daemon-embeddable.jar':('org.jetbrains.kotlin','kotlin-daemon-embeddable','2.5.0','68e7b6065b9270e64143b73156898182f9c167c4922ad921d5c1791872a52f8d'),
'kotlin-script-runtime.jar':('org.jetbrains.kotlin','kotlin-script-runtime','2.5.0','a990932c6a7e24c06da8138f1641366f3ccf6b767c79a703c893e4d198789e21'),
'kotlin-coroutines.jar':('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.8.0','9860906a1937490bf5f3b06d2f0e10ef451e65b95b269f22daf68a3d1f5065c5'),
'annotations.jar':('org.jetbrains','annotations','13.0','ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478')
}
def digest(p):return hashlib.file_digest(p.open('rb'),'sha256').hexdigest()
def download(url, expected, out):
 if out.is_file() and digest(out)==expected:return
 tmp=out.with_suffix(out.suffix+'.part')
 try:
  cmd=['curl','-fsSL','--retry','3','--connect-timeout','20','--max-time','300']
  if 'api.github.com' in url:cmd+=['-H','Accept: application/octet-stream','-H','X-GitHub-Api-Version: 2022-11-28']
  subprocess.run(cmd+[url,'-o',str(tmp)],check=True)
  if digest(tmp)!=expected:raise ValueError(f'Digest mismatch: {out.name}; update pinned digest only after review.')
  tmp.replace(out)
 finally:tmp.unlink(missing_ok=True)
def main():
 p=argparse.ArgumentParser();p.add_argument('out',type=Path);a=p.parse_args();o=a.out.resolve()
 (o/'kotlin').mkdir(parents=True,exist_ok=True)
 for name,(group,artifact,version,h) in KOTLIN.items():
  url=f'https://repo.maven.apache.org/maven2/{group.replace(".","/")}/{artifact}/{version}/{artifact}-{version}.jar'
  download(url,h,o/'kotlin'/name)
 # Host-only decoder; keep exact checksum lock independent of runtime lookup.
 lock=Path(__file__).resolve().parent.parent/'tools/Verity/imageio.sha256'
 (o/'imageio').mkdir(parents=True,exist_ok=True)
 for line in lock.read_text().splitlines():
  h,name=line.split()
  artifact=name.removesuffix('-3.15.3.jar')
  family='common' if artifact.startswith('common-') else 'imageio'
  if artifact not in {'common-lang','common-io','common-image','imageio-core','imageio-metadata','imageio-webp'}:raise ValueError('Unexpected decoder artifact')
  download(f'https://repo.maven.apache.org/maven2/com/twelvemonkeys/{family}/{artifact}/3.15.3/{name}',h,o/'imageio'/name)
 download('https://api.github.com/repos/google/watchface/releases/assets/933707599','b77b94956e1429ee06e814f21aa9d4a0411b270495cbeeaa6dcd87c8e9b2750d',o/'wff-validator.jar')
 print('Verified host tools:',o)
if __name__=='__main__':main()
