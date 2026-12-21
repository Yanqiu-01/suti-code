#!/usr/bin/env python3
"""Check host reports and publish the APK, source and versioned test evidence."""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

root=Path(__file__).resolve().parent.parent
parser=argparse.ArgumentParser()
mode=parser.add_mutually_exclusive_group(required=True)
mode.add_argument('--output',type=Path)
mode.add_argument('--check-only',action='store_true')
args=parser.parse_args()
logs=root/'build-logs/v1'
apk=root/'app/build/outputs/apk/debug/app-debug.apk'
config=(root/'app/build.gradle.kts').read_text()
version=re.search(r'versionName = "([\d.]+)"',config)[1]
code=int(re.search(r'versionCode = (\d+)',config)[1])

def check(ok,message):
    if not ok:
        raise SystemExit(message)

evidence=[]
for name in ('final-tests','final-build','run-runner-tests','test-dex-strings','verify-storage','verify-local-runtime','verify-runtime-selfcheck','verify-minimal-runtime','apk'):
    path=logs/(name+'.log')
    evidence.append(path)
    text=path.read_text()
    if name.startswith('final-'):
        check('BUILD SUCCESSFUL' in text, name+' 未通过')
    elif name=='apk':
        check(path.stat().st_mtime>=apk.stat().st_mtime and 'Verifies' in text and 'ZIP CRC、清单' in text and
              f"versionCode='{code}' versionName='{version}'" in text,'请重新核验 APK')
    elif name=='verify-storage':
        check(all(f'PASS v{i}→v6' in text for i in range(1,6)),'缺少存储迁移结果')
    elif name in ('run-runner-tests','test-dex-strings'):
        check(text.strip().endswith('OK'),name+' 未通过')
    else:
        check('PASSED' in text,name+' 未通过')
for name in ('local-image','native-runtime-verification','minimal-runtime','android-selfcheck'):
    f=root/'build-logs'/(name+'.json')
    check(json.loads(f.read_text())['status']=='PASSED',name+' 未通过');evidence.append(f)
suites={}
for module,directory in [('app','testDebugUnitTest'),('core','test')]:
    xmls=sorted((root/module/'build/test-results'/directory).glob('TEST-*.xml'))
    check(xmls,'缺少测试报告：'+module)
    evidence.extend(xmls)
evidence.append(root/'build-logs/TEST-andcode-runner.xml')
for f in evidence:
    if f.suffix!='.xml':continue
    tags=ET.parse(f).getroot()
    check(all(int(tags.get(k,0))==0 for k in ('errors','failures','skipped')),str(f))
    suites[tags.get('name')]=int(tags.get('tests'))
for required in ('AgentIntegrationTest','StreamingWorkspaceTest','DocumentTextTest','TaskLifecycleTest','WorkbenchComposeTest','BackgroundTaskTest','RenderingStressTest','PdfDocumentsTest','DiagnosticsHostTest','HighRefreshTest'):
    check(any(k.endswith('.'+required) and n>0 for k,n in suites.items()),'缺失测试套件 '+required)
suites['tools.DexStringTableTest']=int(re.search(r'Ran (\d+) tests',(logs/'test-dex-strings.log').read_text())[1])
lint=root/'app/build/reports/lint-results-debug.xml';evidence.append(lint)
issues=ET.parse(lint).getroot().findall('issue')
check(not any(i.get('severity') in ('Fatal','Error') for i in issues),'Lint 有错误')
result=dict(version=version,versionCode=code,testsPassed=sum(suites.values()),failures=0,skipped=0,lintErrors=0,lintWarnings=sum(i.get('severity')=='Warning' for i in issues),apkBytes=apk.stat().st_size)
print(json.dumps(result))
if args.output:
    out=args.output.resolve()
    check((root/'README.md').read_text().startswith('# AndCode 编程台 '+version+'\n'),'请更新说明文档')
    report=(root/'TEST_REPORT.md').read_text()
    check(f'{version}（{code}）' in report and str(result['testsPassed']) in report,'请更新测试报告')
    subprocess.run([sys.executable,str(root/'tools/package-iteration.py'),'--output',str(out)],check=True)
    dest=out/'test-evidence'/version;dest.mkdir(parents=True,exist_ok=True)
    for src in evidence:shutil.copyfile(src,dest/src.name)
    shutil.copyfile(root/'tools/andcode-runner.py',out/'andcode-runner.py')
    (dest/'validation.json').write_text(json.dumps(dict(result,suites=suites),ensure_ascii=False,indent=2)+'\n')
