"""Check the offline catalogue inventory and its signature with OpenSSL."""
from pathlib import Path
import zipfile,hashlib,subprocess,tempfile,sys,os
root=Path(__file__).resolve().parents[1]
app=root/'phone/src/main'
with zipfile.ZipFile(sys.argv[1] if len(sys.argv)>1 else os.environ.get('WEARHYST_CATALOGUE_FILE',str(root/'build/catalogue.whc'))) as z, tempfile.TemporaryDirectory() as td:
    key=app/'res/raw/catalogue_key.der'
    assert len(set(z.namelist()))==len(z.namelist())
    data=z.read('WHC1')
    sig=Path(td)/'sig'
    sig.write_bytes(z.read('signature.der'))
    subprocess.run(['openssl','dgst','-sha256','-verify',key,'-keyform','DER','-signature',sig],input=data,check=True)
    version,*records=data.decode().splitlines()
    assert version.startswith('WHC1 ')
    hashes={r[65:]:r[:64] for r in records}
    assert set(hashes)|{'WHC1','signature.der'}==set(z.namelist())
    for name,digest in hashes.items():
        if hashlib.sha256(z.read(name)).hexdigest()!=digest:raise ValueError(name)
    print(version,len(hashes),'verified objects')
