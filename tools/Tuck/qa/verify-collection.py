from pathlib import Path
import sys, json, hashlib, collections
from PIL import Image
base=Path(sys.argv[1]); opt=Path(sys.argv[2]); report=json.loads((opt/'optimizer-report.json').read_text())
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
rows=report['items']; assert len(rows)==3233
mapping={i['path']:i['output'] for i in rows}; changes=0; counts=collections.Counter()
for i in rows:
 a=base/i['path'];b=opt/i['output']
 assert a.stat().st_size==i['before'] and b.stat().st_size==i['after']
 assert sha(a)==i['input_sha256'] and sha(b)==i['output_sha256']
 assert i['after']<=i['before']
 with Image.open(a) as one, Image.open(b) as two:
  assert one.size==two.size,(i['path'],one.size,two.size)
  x=one.convert('RGBA').tobytes();y=two.convert('RGBA').tobytes()
  assert x==y,i['path']
  if i['rgba_sha256'] is not None:assert hashlib.sha256(x).hexdigest()==i['rgba_sha256'],i['path']
 counts[i['method']]+=1
 if i['method']!='original': changes+=1
 if a.name=='preview.png':assert b.suffix=='.png'
for p in base.rglob('*'):
 if p.is_file():
  rel=p.relative_to(base).as_posix()
  if rel not in mapping and rel!='SHA256SUMS':
   assert (opt/rel).is_file() and sha(p)==sha(opt/rel),rel
print('Independent Pillow 3233/3233 exact RGBA incl alpha=0; unrelated source files byte-identical.')
print('changed',changes,'bytes',report['input_bytes'],'->',report['output_bytes'],'saved',report['saved_bytes'])
print(counts)
