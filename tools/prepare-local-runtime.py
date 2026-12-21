#!/usr/bin/env python3
"""Reproduce APK host executables from hash-pinned official Termux packages (no NDK required)."""
from pathlib import Path
import hashlib,json,subprocess,tempfile,urllib.request
ROOT=Path(__file__).resolve().parent.parent
VENDOR=ROOT/'third_party/local-runtime'
PACKAGES={
 'proot':('5.1.107.104','pool/main/p/proot/proot_5.1.107.104_aarch64.deb','deecd14c8f2e05f2235d9edddc211ba288033091e10dbc06c0619a5af6f064db'),
 'libtalloc':('2.5.0','pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb','556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7'),
 'libandroid-shmem':('0.7','pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb','0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6'),
}
def sha(b):return hashlib.sha256(b).hexdigest()
def download(url,dest,digest):
 if dest.exists():assert sha(dest.read_bytes())==digest,str(dest);return
 dest.parent.mkdir(parents=True,exist_ok=True)
 data=urllib.request.urlopen(url,timeout=90).read();assert sha(data)==digest,url;dest.write_bytes(data)
def main():
 VENDOR.mkdir(parents=True,exist_ok=True)
 target=ROOT/'app/src/main/jniLibs/arm64-v8a';target.mkdir(parents=True,exist_ok=True)
 with tempfile.TemporaryDirectory(prefix='andcode-native-') as temp:
  temp=Path(temp)
  for name,(version,path,digest) in PACKAGES.items():
   archive=VENDOR/'packages'/Path(path).name
   download('https://packages.termux.dev/apt/termux-main/'+path,archive,digest)
   subprocess.run(['dpkg-deb','-x',str(archive),str(temp)],check=True)
  usr=temp/'data/data/com.termux/files/usr'
  files={'libandcode_proot.so':usr/'bin/proot','libandcode_loader.so':usr/'libexec/proot/loader','libtalloc.so':usr/'lib/libtalloc.so.2.5.0','libandroid-shmem.so':usr/'lib/libandroid-shmem.so'}
  hashes={}
  for name,source in files.items():
   data=source.read_bytes()
   # Android extracts lib*.so only. Shorten SONAME/DT_NEEDED in place, keeping every ELF offset.
   if name in ('libandcode_proot.so','libtalloc.so'):
    old=b'libtalloc.so.2\0';new=b'libtalloc.so\0';assert data.count(old)==1
    data=data.replace(old,new+b'\0'*(len(old)-len(new)))
   (target/name).write_bytes(data);hashes[name]=sha(data)
  (VENDOR/'native-sha256.json').write_text(json.dumps(hashes,indent=2)+'\n')
 print(json.dumps({'abi':'arm64-v8a','files':hashes},indent=2))
if __name__=='__main__':main()
