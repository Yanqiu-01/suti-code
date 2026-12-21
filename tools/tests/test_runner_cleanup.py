import base64,hashlib,http.client,importlib.util,io,json,os,tempfile,threading,time,unittest,uuid,zipfile
from pathlib import Path
from unittest.mock import patch
import stat
import subprocess

spec=importlib.util.spec_from_file_location('andcode_runner',Path(__file__).resolve().parents[1]/'andcode-runner.py')
runner=importlib.util.module_from_spec(spec);spec.loader.exec_module(runner)

class RunnerCleanupTests(unittest.TestCase):
 def setUp(self):
  self.temp=tempfile.TemporaryDirectory();self.jobs=runner.Jobs(Path(self.temp.name)/'jobs')
 def tearDown(self):
  self.jobs.close();self.temp.cleanup()
 def data(self,files=None,command='echo ok'):
  files=files or {'a.txt':'hello'};buf=io.BytesIO()
  with zipfile.ZipFile(buf,'w') as z:
   for k,v in files.items():z.writestr(zipfile.ZipInfo(k,(2026,1,1,0,0,0)),v)

  raw=buf.getvalue()
  return {'command':command,'directory':'.','timeout_seconds':5,'snapshot_sha256':hashlib.sha256(raw).hexdigest(),'snapshot_zip':base64.b64encode(raw).decode()}
 def run_job(self,files=None,command='echo ok'):
  jid=str(uuid.uuid4());self.jobs.create(jid,self.data(files,command))
  for _ in range(100):
   d=self.jobs.view(jid)
   if d['state'] in runner.TERMINAL:return jid,d
   time.sleep(.05)
  self.fail('job timed out')
 def test_prune_reclaims_old_jobs_keeps_recent_and_preserves_replay_guard(self):
  old_id,old_meta=self.run_job(files={'big.bin':'x'*4096},command='printf out > result.zip')
  new_id,_=self.run_job(files={'small.txt':'y'},command='printf fresh > app.apk')
  # Make old job older than max age and trigger prune.
  p=self.jobs.root/old_id/'job.json'
  d=json.loads(p.read_text());d['finished']=time.time()-10*24*3600;p.write_text(json.dumps(d))
  res=self.jobs.prune(max_bytes=1024,max_age=3600,keep_recent=1,max_jobs=1)
  self.assertEqual(1,res['pruned_jobs'])
  self.assertGreaterEqual(res['freed_bytes'],4096)
  self.assertFalse((self.jobs.root/old_id/'work').exists())
  self.assertFalse((self.jobs.root/old_id/'home').exists())
  self.assertFalse((self.jobs.root/old_id/'output.log').exists())
  self.assertTrue((self.jobs.root/old_id/'job.json').is_file())
  self.assertTrue(self.jobs.view(old_id).get('pruned'))
  # Recent job kept and its artifact remains readable.
  self.assertTrue((self.jobs.root/new_id/'work'/'app.apk').is_file())
  with self.jobs.artifact(new_id,'app.apk') as (f,size):
   self.assertEqual(b'fresh',f.read());self.assertEqual(5,size)
  # Pruned artifact gives KeyError instead of corrupt read.
  with self.assertRaises(KeyError):
   with self.jobs.artifact(old_id,'result.zip'):pass
  # Replay guard: same job ID with different command still rejected!
  with self.assertRaises(ValueError):
   self.jobs.create(old_id,self.data(command='echo replay'))
  # Idempotent repeat with same fingerprint returns stored terminal job without rerunning.
  same=self.jobs.create(old_id,self.data(files={'big.bin':'x'*4096},command='printf out > result.zip'))
  self.assertEqual('COMPLETED',same['state'])
 def test_wait_timeout_does_not_leave_active_job_entries(self):
  with patch.object(subprocess.Popen, 'wait', autospec=True,
                    side_effect=subprocess.TimeoutExpired('fixture', 5)):
   jid,receipt=self.run_job()
   self.assertEqual('COMPLETED',receipt['state'])
   limit=time.monotonic()+5
   while jid in self.jobs.threads and time.monotonic()<limit:time.sleep(.02)
   for table in (self.jobs.threads,self.jobs.items,self.jobs.processes,self.jobs.last_store):
    self.assertNotIn(jid,table)
  self.assertEqual('COMPLETED',self.run_job()[1]['state'])

 def test_prune_removes_read_only_go_cache_without_touching_link_target(self):
  jid,_=self.run_job()
  limit=time.monotonic()+5
  while jid in self.jobs.threads and time.monotonic()<limit:time.sleep(.02)
  self.assertNotIn(jid,self.jobs.threads)
  external=Path(self.temp.name)/'outside';external.mkdir()
  witness=external/'keep.txt';witness.write_text('keep')
  external.chmod(0o555)
  module=self.jobs.root/jid/'home'/'go'/'pkg'/'mod'/'module@v1'
  module.mkdir(parents=True)
  source=module/'go.mod';source.write_text('module example');source.chmod(0o444)
  (module/'outside').symlink_to(external,target_is_directory=True)
  module.chmod(0o555)
  try:
   result=self.jobs.prune(keep_recent=0)
   self.assertEqual(1,result['pruned_jobs'])
   self.assertFalse(module.exists())
   self.assertEqual('keep',witness.read_text())
   self.assertEqual(0o555,stat.S_IMODE(external.stat().st_mode))
  finally:
   external.chmod(0o700)
   if module.exists():module.chmod(0o700)

 def test_prune_respects_active_artifact_read_lock(self):
  jid,_=self.run_job(command='printf data > out.zip')
  with self.jobs.artifact(jid,'out.zip') as (f,_):
   res=self.jobs.prune(max_bytes=0,max_age=0,keep_recent=0,max_jobs=0)
   self.assertEqual(0,res['pruned_jobs'])
   self.assertEqual(b'data',f.read())
  res2=self.jobs.prune(max_bytes=0,max_age=0,keep_recent=0,max_jobs=0)
  self.assertEqual(1,res2['pruned_jobs'])
  self.assertFalse((self.jobs.root/jid/'work').exists())
 def test_http_prune_endpoint_clears_finished_jobs(self):
  jid,_=self.run_job(files={'a.bin':'z'*2048})
  token='test-token'
  server=runner.ThreadingHTTPServer(('127.0.0.1',0),runner.make_handler(self.jobs,token))
  t=threading.Thread(target=server.serve_forever,daemon=True);t.start()
  try:
   conn=http.client.HTTPConnection('127.0.0.1',server.server_port,timeout=5)
   body=json.dumps({'keep_recent':0}).encode()
   conn.request('POST','/v1/jobs/prune',body,{'Authorization':'Bearer '+token,'Content-Type':'application/json','Content-Length':str(len(body))})
   r=conn.getresponse();payload=json.loads(r.read())
   self.assertEqual(200,r.status)
   self.assertEqual(1,payload['pruned_jobs'])
   self.assertGreaterEqual(payload['freed_bytes'],2048)
   self.assertFalse((self.jobs.root/jid/'work').exists())
  finally:
   server.shutdown();server.server_close()

if __name__=='__main__':unittest.main()
