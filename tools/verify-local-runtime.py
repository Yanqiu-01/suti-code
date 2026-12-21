#!/usr/bin/env python3
"""Verify bundled ELF executables, corresponding sources, and the pinned bootstrap image."""
from pathlib import Path
import hashlib,json,os,struct,subprocess,urllib.request
ROOT=Path(__file__).resolve().parent.parent
VENDOR=ROOT/'third_party/local-runtime'
sha=lambda b:hashlib.sha256(b).hexdigest()
expected=json.loads((VENDOR/'native-sha256.json').read_text())
assert json.loads((ROOT/'app/src/main/assets/runtime/native-sha256.json').read_text())==expected
files=[]
for name,digest in expected.items():
 p=ROOT/'app/src/main/jniLibs/arm64-v8a'/name;b=p.read_bytes();assert sha(b)==digest,name
 assert b[:6]==b'\x7fELF\x02\x01' and struct.unpack_from('<H',b,18)[0]==183,name
 offset=struct.unpack_from('<Q',b,32)[0];entry,count=struct.unpack_from('<HH',b,54)
 alignments=[]
 for i in range(count):
  at=offset+i*entry
  if struct.unpack_from('<I',b,at)[0]==1:
   alignment=struct.unpack_from('<Q',b,at+48)[0];assert alignment>=16384,(name,alignment);alignments.append(alignment)
 if name in ('libandcode_proot.so','libtalloc.so'):assert b'libtalloc.so.2\0' not in b
 result=subprocess.run(['readelf','-d',str(p)],check=True,text=True,capture_output=True)
 files.append({'name':name,'bytes':len(b),'sha256':digest,'loadAlignment':alignments,'dynamicDependencies':result.stdout.splitlines()})
sources=json.loads((VENDOR/'sources.json').read_text())
for source in sources['sources']:assert sha((ROOT/source['path']).read_bytes())==source['sha256'],source['path']
for package,digest in [('proot_5.1.107.104_aarch64.deb','deecd14c8f2e05f2235d9edddc211ba288033091e10dbc06c0619a5af6f064db'),('libtalloc_2.5.0_aarch64.deb','556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7'),('libandroid-shmem_0.7_aarch64.deb','0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6')]:assert sha((VENDOR/'packages'/package).read_bytes())==digest
assert list((VENDOR/'licenses').rglob('*COPYING*'))
image=ROOT/'build/local-runtime/ubuntu-base.tar.gz';image.parent.mkdir(parents=True,exist_ok=True)
if not image.is_file():
 temporary=image.with_suffix('.part')
 urllib.request.urlretrieve('https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.3-base-arm64.tar.gz',temporary)
 os.replace(temporary,image)
assert sha(image.read_bytes())=='7b2dced6dd56ad5e4a813fa25c8de307b655fdabc6ea9213175a92c48dabb048'
for script in ('bootstrap.sh','go-tools.sh','android-sdk.sh','android-check.sh'):subprocess.run(['bash','-n',str(ROOT/'app/src/main/assets/runtime'/script)],check=True)
report={'status':'PASSED','abi':'arm64-v8a','nativeFiles':files,'sourceFilesVerified':len(sources['sources']),'imageBytes':image.stat().st_size,'imageSha256':sha(image.read_bytes()),'hostOnly':True}
log=ROOT/'build-logs/native-runtime-verification.json';log.parent.mkdir(exist_ok=True);log.write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps({k:v for k,v in report.items() if k!='nativeFiles'},indent=2))
