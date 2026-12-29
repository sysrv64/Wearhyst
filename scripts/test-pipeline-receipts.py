#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Negative controls on an actual Awa-built APK + WEARBUILD1 receipt; never uses release keys."""
import argparse,json,shutil,subprocess,tempfile
from pathlib import Path

def run(args,case,apk,receipt,transform=None,mutate_apk=False,missing=False):
    d=args.out/case;d.mkdir()
    a=d/apk.name;shutil.copyfile(apk,a)
    if mutate_apk:
        with a.open('r+b') as f:
            f.seek(0);b=f.read(1);f.seek(0);f.write(bytes([b[0]^1]))
    text=receipt.read_text()
    if transform:text=transform(text)
    if not missing:(d/receipt.name).write_text(text)
    report=args.out/(case+'.json')
    cmd=['java','-Djava.awt.headless=true','-Xmx768m','-cp',args.classpath,'studio.sysrv.verity.MainKt','receipt-matrix',str(d),
        '--whc',str(args.whc),'--key',str(args.key),'--min-revision',str(args.min_revision),'--full','no','--report',str(report)]
    r=subprocess.run(cmd,capture_output=True,text=True,timeout=180)
    (args.out/(case+'.log')).write_text(r.stdout+'\n'+r.stderr)
    result=json.loads(report.read_text());codes={x['code'] for x in result['findings']}
    if case=='valid':
        assert r.returncode==2 and 'RECEIPT_CHAIN_BOUND' in codes and 'RECEIPT_OFFICIAL_NOT_RUN' in codes,(case,result)
        assert not any(x['severity']=='ERROR' for x in result['findings']),(case,result)
    else:
        assert r.returncode==1 and ('RECEIPT_CHAIN_INVALID' in codes or 'RECEIPT_MATRIX_PAIRING' in codes),(case,result)
        assert 'RECEIPT_CHAIN_BOUND' not in codes,(case,result)
    return {'case':case,'exit_code':r.returncode,'codes':sorted(codes)}

def change_field(text,key):
    lines=text.splitlines()
    for i,line in enumerate(lines):
        if line.startswith(key+'\t'):
            v=line.split('\t')[1];lines[i]=key+'\t'+('0' if v[0]!='0' else '1')+v[1:];break
    else:raise ValueError('No field '+key)
    return '\n'.join(lines)+'\n'
def change_resource(text):
    lines=text.splitlines()
    for i,line in enumerate(lines):
        if line.startswith('resource\toptimized\t'):
            p=line.split('\t');p[-1]='0'*64;lines[i]='\t'.join(p);break
    else:raise ValueError('No resource')
    return '\n'.join(lines)+'\n'

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('apk',type=Path);p.add_argument('--receipt',type=Path);p.add_argument('--whc',required=True,type=Path);p.add_argument('--key',type=Path,required=True)
    p.add_argument('--min-revision',type=int,default=8);p.add_argument('--classpath',required=True);p.add_argument('--out',required=True,type=Path)
    a=p.parse_args();a.out.mkdir()
    apk=a.apk.resolve();receipt=a.receipt or apk.with_suffix('.receipt.tsv')
    rows=[run(a,'valid',apk,receipt),run(a,'duplicate-field',apk,receipt,lambda s:s.replace('WEARBUILD1\n','WEARBUILD1\nface\textra\n',1)),
          run(a,'signed-index-mismatch',apk,receipt,lambda s:change_field(s,'indexSha256')),
          run(a,'profile-digest-mismatch',apk,receipt,lambda s:change_field(s,'loweredXmlSha256')),
          run(a,'resource-inventory-tamper',apk,receipt,change_resource),
          run(a,'apk-tamper',apk,receipt,mutate_apk=True),
          run(a,'missing-receipt',apk,receipt,missing=True)]
    (a.out/'results.json').write_text(json.dumps(rows,indent=2)+'\n');print('7/7 actual receipt negative controls passed.')
if __name__=='__main__':main()
