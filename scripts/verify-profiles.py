#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Verify actual lowered XML files and create the publisher's source-bound compatibility report."""
import argparse,hashlib,json,subprocess
from pathlib import Path
from collections import defaultdict
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def main():
 p=argparse.ArgumentParser();p.add_argument('matrix',type=Path);p.add_argument('validator',type=Path);p.add_argument('out',type=Path);p.add_argument('--runtime-constraints',type=Path);a=p.parse_args()
 rows=json.loads((a.matrix/'lowering.json').read_text())
 faces={}
 for r in rows:
  n=r['wff_version'];path=a.matrix/r['face']/f'v{n}.xml'
  diagnostics=r['diagnostics'];reason='; '.join(d['message'] for d in diagnostics if d['severity'] in ('ERROR','WARNING')) or 'Exact authored endpoint/logic profile; native device rendering not tested.'
  status='unsupported';digest=None
  if r['lowered']:
   if not path.is_file() or sha(path)!=r['output_sha256']:raise ValueError(f'Changed lowered XML: {path}')
   # The portable Verity scene parser and catalogue XML contract are bounded
   # to 16 MiB. Never advertise an oversized profile we cannot independently
   # prove, even if the lowering compiler can serialize it.
   if path.stat().st_size > (16 << 20):
    reason=f'Lowered XML {path.stat().st_size} bytes exceeds 16 MiB verified-scene bound; exact runtime evidence unavailable.'
    diagnostics=diagnostics+[dict(severity='ERROR',code='VERITY_XML_LIMIT',message=reason,count=1,location=None)]
   else:
    result=subprocess.run(['java','-jar',str(a.validator),str(n),str(path)],capture_output=True,text=True)
    ok=result.returncode==0 and 'PASSED' in result.stdout+result.stderr
    if ok:
     status='verified_exact' if r['exact'] else 'verified_degraded'
     digest=r['output_sha256']
    else: reason='Official validator rejected compiled profile.'
  face=faces.setdefault(r['id'],dict(id=r['id'],source_sha256=r['source_sha256'],versions=[]))
  if face['source_sha256']!=r['source_sha256']:raise ValueError('Mixed source hashes')
  rec=dict(wff_version=n,api_level=r['api_level'],status=status,reason=reason[:1900],diagnostics=diagnostics)
  if digest:rec['output_sha256']=digest
  face['versions'].append(rec)
 if a.runtime_constraints:
  limits=json.loads(a.runtime_constraints.read_text())
  if limits.get('schema')!=1:raise ValueError('Unknown runtime constraint schema')
  for constraint in limits['constraints']:
   face=faces[constraint['id']]
   if face['source_sha256']!=constraint['source_sha256']:raise ValueError('Runtime memory constraint is stale; remeasure '+constraint['id'])
   row=next(r for r in face['versions'] if r['wff_version']==constraint['wff_version'])
   if constraint['max_ambient_bytes']<=constraint['ambient_limit_bytes']:raise ValueError('Invalid runtime memory constraint')
   row['status']='unsupported';row['reason']=constraint['reason'];row.pop('output_sha256',None)
   row.setdefault('diagnostics',[]).append(dict(severity='ERROR',code='AMBIENT_MEMORY_LIMIT',message=constraint['reason'],count=1,location=None))
 a.out.write_text(json.dumps({'schema':1,'faces':list(faces.values())},ensure_ascii=False,indent=2)+'\n')
 print('Validated',len(rows),'face/version records')
if __name__=='__main__':main()
