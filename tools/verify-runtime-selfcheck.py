#!/usr/bin/env python3
"""Run the APK's Android self-check script on the build host, with explicit host tool paths."""
from pathlib import Path
import datetime
import hashlib
import json
import os
import platform
import shutil
import subprocess
import zipfile

root=Path(__file__).resolve().parent.parent
sdk=os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
if not sdk:
    sdk=next(line.split('=',1)[1] for line in (root/'local.properties').read_text().splitlines() if line.startswith('sdk.dir='))
sdk=Path(sdk)
work=root/'build/local-runtime/host-check'
work.mkdir(parents=True,exist_ok=True)
script=root/'app/src/main/assets/runtime/android-check.sh'
env=os.environ.copy()
if platform.machine() in ('aarch64','arm64'):
    qemu=shutil.which('qemu-x86_64')
    assert qemu, 'ARM64 host needs qemu-x86_64 and x86_64 glibc'
    aapt=root/'tools/aapt2'
else:
    qemu=work/'exec-host'
    qemu.write_text('#!/bin/sh\nif [ "$1" = "-L" ]; then shift 2; fi\nexec "$@"\n')
    qemu.chmod(0o700)
    aapt=sdk/'build-tools/36.1.0/aapt2'
env.update(ANDROID_HOME=str(sdk),ANDCODE_DATA=str(work),ANDCODE_AAPT2=str(aapt),ANDCODE_QEMU=str(qemu),ANDCODE_QEMU_PREFIX='/')
result=subprocess.run(['bash',str(script)],env=env,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
print(result.stdout,end='')
assert result.returncode==0 and 'ANDCODE_ANDROID_READY' in result.stdout, 'production Android self-check failed'
apk=work/'selftest/AndCode-environment-check.apk'
with zipfile.ZipFile(apk) as archive:
    assert archive.testzip() is None
    for name in ['AndroidManifest.xml','resources.arsc','classes.dex']:
        assert name in archive.namelist(), name
    assert b'Ldev/andcode/environmentcheck/Check;' in archive.read('classes.dex')
report={'status':'PASSED','verifiedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'hostOnly':True,'productionScriptSha256':hashlib.sha256(script.read_bytes()).hexdigest(),'apkSha256':hashlib.sha256(apk.read_bytes()).hexdigest(),'apkBytes':apk.stat().st_size,'steps':['resources','java','dex','zipalign-16KiB','apk-signature']}
(root/'build-logs/android-selfcheck.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report,indent=2))
