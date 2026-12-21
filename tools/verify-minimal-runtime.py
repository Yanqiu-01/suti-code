#!/usr/bin/env python3
"""Verify the production installer package plan without executing it on the host."""
from pathlib import Path
import hashlib
import json
import shlex
import subprocess

root=Path(__file__).resolve().parent.parent
assets=root/'app/src/main/assets/runtime'
expected=['ca-certificates','curl','git','python3','python3-venv','python3-pip','unzip','zip']
scripts={name:(assets/name).read_text() for name in ('bootstrap.sh','go-tools.sh','android-sdk.sh')}
for name in scripts:
    subprocess.run(['bash','-n',str(assets/name)],check=True)
base_line=next(line for line in scripts['bootstrap.sh'].splitlines() if line.startswith('$APT ') and ' install ' in line)
words=shlex.split(base_line)
packages=words[words.index('install')+1:]
assert packages==expected, f'Unexpected base packages: {packages}'
for unwanted in ('nodejs','npm','openjdk','build-essential','qemu-user','golang'):
    assert unwanted not in base_line, f'Heavy optional dependency entered base: {unwanted}'
assert 'install golang-go' in scripts['go-tools.sh'] and 'ANDCODE_GO_READY' in scripts['go-tools.sh']
assert 'CGO_ENABLED=0' in scripts['go-tools.sh']
assert 'install openjdk-17-jdk-headless openjdk-21-jdk-headless qemu-user-static' in scripts['android-sdk.sh']
manager=(root/'app/src/main/java/dev/andcode/workbench/LocalEnvironmentManager.kt').read_text()
assert 'if(includeGo && !initialState().goReady)' in manager
assert 'if(includeAndroid && !androidReady.isFile)' in manager
assert 'acceptedSdkLicense' in manager
ui=(root/'app/src/main/java/dev/andcode/workbench/ExecutionSettings.kt').read_text()
assert 'var android by remember{mutableStateOf(false)}' in ui
assert 'var go by remember{mutableStateOf(false)}' in ui
assert '.andcode-go-ready' in manager
assert 'Shell_OK' in manager and 'if command -v' in manager
spec=(root/'core/src/main/kotlin/dev/andcode/core/LocalEnvironment.kt').read_text()
assert '768L*1024*1024' in spec.replace(' ','')
result={'status' :'PASSED','execution':'static-production-package-plan','basePackages':packages,'defaultAndroid':False,'defaultGo':False,'installScripts':{name:hashlib.sha256((assets/name).read_bytes()).hexdigest() for name in scripts}}
(root/'build-logs/minimal-runtime.json').write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(result,indent=2))
