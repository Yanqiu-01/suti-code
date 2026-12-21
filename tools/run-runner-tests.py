#!/usr/bin/env python3
"""Run the host runner suite and emit reproducible JUnit XML evidence."""
import sys,time,unittest,xml.etree.ElementTree as ET
from pathlib import Path
root=Path(__file__).resolve().parent.parent
class Result(unittest.TextTestResult):
 def startTest(self,test):
  self.started=time.monotonic();super().startTest(test)
 def stopTest(self,test):
  status='failure' if any(t is test for t,_ in self.failures) else 'error' if any(t is test for t,_ in self.errors) else 'skipped' if any(t is test for t,_ in self.skipped) else 'passed'
  detail=next((s for t,s in self.failures+self.errors+self.skipped if t is test),'')
  self.records.append((test.id(),time.monotonic()-self.started,status,detail));super().stopTest(test)
 def __init__(self,*args,**kwargs):super().__init__(*args,**kwargs);self.records=[]
suite=unittest.defaultTestLoader.discover(str(root/'tools/tests'),pattern='test_*.py')
result=unittest.TextTestRunner(verbosity=2,resultclass=Result).run(suite)
xml=ET.Element('testsuite',name='andcode.runner',tests=str(result.testsRun),failures=str(len(result.failures)),errors=str(len(result.errors)),skipped=str(len(result.skipped)))
for name,seconds,status,detail in result.records:
 case=ET.SubElement(xml,'testcase',classname='andcode.runner',name=name,time=f'{seconds:.6f}')
 if status!='passed':ET.SubElement(case,status).text=detail
out=root/'build-logs';out.mkdir(exist_ok=True);ET.ElementTree(xml).write(out/'TEST-andcode-runner.xml',encoding='utf-8',xml_declaration=True)
sys.exit(0 if result.wasSuccessful() else 1)
