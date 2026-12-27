"""Host-only integration checks; every process uses a disposable temporary workspace."""
import base64,hashlib,importlib.util,io,json,os,signal,stat,tempfile,threading,time,unittest,urllib.error,urllib.request,uuid,zipfile
from pathlib import Path
from http.server import ThreadingHTTPServer
from unittest import mock
spec=importlib.util.spec_from_file_location('andcode_runner',Path(__file__).resolve().parents[1]/'andcode-runner.py')
runner=importlib.util.module_from_spec(spec);spec.loader.exec_module(runner)

class RunnerTest(unittest.TestCase):
 def setUp(self):
  self.temp=tempfile.TemporaryDirectory(prefix='andcode-runner-test-');self.jobs=runner.Jobs(Path(self.temp.name)/'jobs')
 def tearDown(self):
  self.jobs.close();self.temp.cleanup()
 def data(self,files=None,command='python3 -c "print(42)"',timeout=5,entries=None):
  out=io.BytesIO()
  with zipfile.ZipFile(out,'w',zipfile.ZIP_DEFLATED) as z:
   if entries:
    for name,text,mode in entries:
     info=zipfile.ZipInfo(name);info.external_attr=mode<<16;z.writestr(info,text)
   else:
    for name,text in (files or {'main.py':'print(42)\n'}).items():z.writestr(name,text)
  raw=out.getvalue()
  return dict(command=command,directory='.',timeout_seconds=timeout,snapshot_zip=base64.b64encode(raw).decode(),snapshot_sha256=hashlib.sha256(raw).hexdigest())
 def start(self,data):
  jid=str(uuid.uuid4());self.jobs.create(jid,data);return jid
 def wait(self,jid,seconds=8):
  end=time.monotonic()+seconds
  while time.monotonic()<end:
   d=self.jobs.view(jid)
   if d['state'] in runner.TERMINAL and jid not in self.jobs.processes:return d
   time.sleep(.02)
  self.fail('job did not stop: '+repr(self.jobs.view(jid)))
 def test_successful_exit_returns_output_and_snapshot(self):
  data=self.data();d=self.wait(self.start(data));self.assertEqual('COMPLETED',d['state']);self.assertEqual(0,d['exit_code']);self.assertIn('42',d['output']);self.assertEqual(data['snapshot_sha256'],d['snapshot_sha256'])
 def test_failed_test_can_be_fixed_in_a_new_candidate_without_mutating_first(self):
  files={'main.py':'def add(a,b): return a-b\n','test_main.py':'import unittest\nfrom main import add\nclass Test(unittest.TestCase):\n def test_add(self): self.assertEqual(3,add(1,2))\n'}
  first=self.start(self.data(files,'python3 -m unittest -v'));failed=self.wait(first);self.assertEqual('FAILED',failed['state']);self.assertIn('AssertionError',failed['output'])
  files['main.py']='def add(a,b): return a+b\n';second=self.start(self.data(files,'python3 -m unittest -v'));passed=self.wait(second);self.assertEqual('COMPLETED',passed['state']);self.assertIn('OK',passed['output']);self.assertIn('a-b',(self.jobs.root/first/'work/main.py').read_text())
 def test_same_id_is_idempotent_and_never_runs_command_twice(self):
  data=self.data(command='printf x >> count.txt; cat count.txt');jid=self.start(data);self.wait(jid);self.jobs.create(jid,data);self.assertEqual('x',(self.jobs.root/jid/'work/count.txt').read_text())
 def test_same_id_with_different_arguments_is_rejected(self):
  data=self.data();jid=self.start(data);self.wait(jid);data['command']='echo changed'
  with self.assertRaises(ValueError):self.jobs.create(jid,data)
 def test_cancel_before_post_creates_tombstone(self):
  jid=str(uuid.uuid4());self.jobs.cancel(jid)
  with self.assertRaises(ValueError):self.jobs.create(jid,self.data())
  self.assertEqual('CANCELLED',self.jobs.view(jid)['state']);self.assertNotIn(jid,self.jobs.processes)
 def test_timeout_and_cancel_kill_the_process_group(self):
  for action in ('timeout','cancel'):
   jid=self.start(self.data(command='sleep 30 & echo $! > child.pid; wait',timeout=1 if action=='timeout' else 5))
   pidfile=self.jobs.root/jid/'work/child.pid';end=time.monotonic()+2
   while not pidfile.exists() and time.monotonic()<end:time.sleep(.02)
   self.assertTrue(pidfile.exists());pid=int(pidfile.read_text())
   if action=='cancel':self.jobs.cancel(jid)
   d=self.wait(jid);self.assertEqual('TIMED_OUT' if action=='timeout' else 'CANCELLED',d['state'])
   state=Path(f'/proc/{pid}/stat');self.assertTrue(not state.exists() or state.read_text().split()[2]=='Z')
 def test_background_child_is_killed_after_shell_exits(self):
  jid=self.start(self.data(command='sleep 30 & echo $! > child.pid'));self.wait(jid);pid=int((self.jobs.root/jid/'work/child.pid').read_text());state=Path(f'/proc/{pid}/stat');self.assertTrue(not state.exists() or state.read_text().split()[2]=='Z')
 def test_detached_descendant_cannot_hold_the_output_poll_forever(self):
  jid=self.start(self.data(command="python3 -c 'import os,time;os.setsid();time.sleep(30)' & echo $! > detached.pid",timeout=3))
  try:
   d=self.wait(jid,5);self.assertEqual('COMPLETED',d['state'])
  finally:
   p=self.jobs.root/jid/'work/detached.pid'
   if p.exists():
    try:os.kill(int(p.read_text()),signal.SIGKILL)
    except ProcessLookupError:pass
 def test_archive_rejects_traversal_links_duplicates_credentials_and_directories(self):
  bad=[('../outside','x',stat.S_IFREG),('/tmp/escaped','x',stat.S_IFREG),('a\\b','x',stat.S_IFREG),('.env','secret',stat.S_IFREG),('link','/tmp',stat.S_IFLNK),('dir/','',stat.S_IFDIR)]
  for entry in bad:
   with self.subTest(entry=entry),self.assertRaises(ValueError):self.start(self.data(entries=[entry]))
  with self.assertRaises(ValueError):self.start(self.data(entries=[('a','one',stat.S_IFREG),('a','two',stat.S_IFREG)]))
 def test_archive_expansion_and_digest_must_match(self):
  data=self.data();data['snapshot_sha256']='0'*64
  with self.assertRaises(ValueError):self.start(data)
  with mock.patch.object(runner,'MAX_EXPANDED',8),self.assertRaises(ValueError):self.start(self.data({'large':'a'*100}))
 def test_stream_upload_preserves_bytes_and_enforces_lengths(self):
  data=self.data({'sample.txt':'stream success'},'cat sample.txt')
  raw=base64.b64decode(data.pop('snapshot_zip'))
  meta=json.dumps(data).encode();body=len(meta).to_bytes(4,'big')+meta+raw
  jid=str(uuid.uuid4())
  with mock.patch.object(runner,'MAX_ZIP',len(raw)-1),self.assertRaises(ValueError):
   runner.receive_snapshot(self.jobs,jid,io.BytesIO(body),len(body))
  for bad in (body[:-1],b'\xff'*4+body[4:],body[:-1]+bytes([body[-1]^1])):
   with self.assertRaises(ValueError):runner.receive_snapshot(self.jobs,jid,io.BytesIO(bad),len(body))
  runner.receive_snapshot(self.jobs,jid,io.BytesIO(body),len(body))
  result=self.wait(jid);self.assertEqual('stream success',result['output']);self.assertEqual(data['snapshot_sha256'],result['snapshot_sha256'])
 def test_stream_http_accepts_over_64_mib(self):
  self.assertEqual(512*1024*1024,runner.MAX_EXPANDED)
  out=io.BytesIO()
  with zipfile.ZipFile(out,'w',zipfile.ZIP_DEFLATED) as archive:
   with archive.open('payload','w') as dest:
    block=bytes(1024*1024)
    for _ in range(65):dest.write(block)
  raw=out.getvalue();meta=json.dumps(dict(command='wc -c < payload',snapshot_sha256=hashlib.sha256(raw).hexdigest())).encode()
  body=len(meta).to_bytes(4,'big')+meta+raw
  server=ThreadingHTTPServer(('127.0.0.1',0),runner.make_handler(self.jobs,'fixture'));thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
  try:
   jid=str(uuid.uuid4());base=f'http://127.0.0.1:{server.server_port}/v1/'
   headers={'Authorization':'Bearer fixture','Content-Type':runner.SNAPSHOT_TYPE}
   with urllib.request.urlopen(urllib.request.Request(base+'health',headers=headers),timeout=5) as res:self.assertTrue(json.load(res)['stream_snapshot'])
   with urllib.request.urlopen(urllib.request.Request(base+'jobs/'+jid,data=body,headers=headers),timeout=30) as res:self.assertEqual(jid,json.load(res)['job_id'])
   self.assertEqual(str(65*1024*1024),self.wait(jid)['output'].strip())
  finally:server.shutdown();server.server_close();thread.join(2)
 def test_only_one_active_job_and_no_history_quota(self):
  jid=self.start(self.data(command='sleep 5'))
  with self.assertRaises(ValueError):self.start(self.data())
  self.jobs.cancel(jid);self.wait(jid)
  for _ in range(205):self.jobs.cancel(str(uuid.uuid4()))
  self.assertEqual('COMPLETED',self.wait(self.start(self.data()))['state'])
  self.assertEqual('CANCELLED',self.jobs.view(jid)['state'])
  self.assertTrue((self.jobs.root/jid/'job.json').is_file())
 def test_large_command_with_default_and_capped_deadline(self):
  data=self.data(command='#'+'x'*200000+'\nprintf large-ok')
  del data['timeout_seconds']
  d=self.wait(self.start(data));self.assertEqual('large-ok',d['output']);self.assertEqual(runner.DEFAULT_TIMEOUT_SECONDS,d['timeout_seconds'])
  self.assertEqual('COMPLETED',self.wait(self.start(self.data(timeout=7200)))['state'])
  with self.assertRaises(ValueError):self.start(self.data(timeout=-1))
  with self.assertRaises(ValueError):self.start(self.data(timeout=7201))

 def test_secret_file_is_created_with_strict_0600_mode(self):
  secret_path=Path(self.temp.name)/'secret_dir'/'token'
  runner.write_secret_file(secret_path,'secret-token-value')
  self.assertEqual('secret-token-value',secret_path.read_text())
  self.assertEqual(0o600,stat.S_IMODE(secret_path.stat().st_mode))
 def test_output_is_bounded_and_secret_environment_is_not_inherited(self):
  with mock.patch.dict(os.environ,{'OPENAI_API_KEY':'do-not-inherit'}):
   data=self.data(command='python3 -c "import os; print(os.environ.get(\'OPENAI_API_KEY\',\'CLEAN\'));print(\'x\'*100000)"');jid=self.start(data);d=self.wait(jid)
  self.assertLessEqual(len(d['output']),runner.MAX_OUTPUT);self.assertNotIn('do-not-inherit',d['output']);self.assertNotIn('OPENAI_API_KEY',d['output'])
 def test_restart_marks_unknown_job_interrupted_without_replay(self):
  jid=str(uuid.uuid4());self.jobs.store(jid,dict(job_id=jid,state='RUNNING',command='touch must-not-exist',output='',fingerprint='prior'))
  restarted=runner.Jobs(self.jobs.root);self.assertEqual('INTERRUPTED',restarted.view(jid)['state']);self.assertFalse((self.jobs.root/jid/'must-not-exist').exists());restarted.close()
 def test_all_artifacts_are_indexed_past_old_quota(self):
  result=self.wait(self.start(self.data(command='for i in $(seq 1 70); do printf abc > "$i.png"; done')))
  self.assertEqual(70,len(result['artifacts']))
 def test_artifacts_have_size_digest_and_skip_symlinks(self):
  jid=self.start(self.data(command='printf payload > app.apk; ln -s /etc/passwd leaked.zip'));d=self.wait(jid);self.assertEqual(1,len(d['artifacts']));a=d['artifacts'][0];self.assertEqual('app.apk',a['path']);self.assertEqual(7,a['bytes']);self.assertEqual(hashlib.sha256(b'payload').hexdigest(),a['sha256'])
 def test_media_retained_on_failure_and_not_carried_to_next_job(self):
  data=self.data({'original.png':'unchanged','logo.JPEG':'old'},command='mkdir outputs; printf new > logo.JPEG; printf png > outputs/灯下.png; printf movie > outputs/灯下.mp4; echo "AssertionError: index"; exit 1')
  jid=self.start(data);d=self.wait(jid)
  self.assertEqual(('FAILED',1),(d['state'],d['exit_code']));self.assertIn('AssertionError: index',d['output'])
  self.assertEqual({'logo.JPEG','outputs/灯下.png','outputs/灯下.mp4'},{a['path'] for a in d['artifacts']})
  second=self.wait(self.start(self.data(command='test ! -e outputs/灯下.mp4')))
  self.assertEqual('COMPLETED',second['state'])
  with self.jobs.artifact(jid,'outputs/灯下.mp4') as (f,size):self.assertEqual((b'movie',5),(f.read(),size))
 def test_registered_media_download_with_unicode_and_spaces(self):
  name='成品/灯下 100% #1.mp4';jid=self.start(self.data(command=f"mkdir 成品; printf movie > '{name}'"));self.wait(jid)
  token='fixture-test';server=ThreadingHTTPServer(('127.0.0.1',0),runner.make_handler(self.jobs,token));thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
  def fetch(path):
   url=f'http://127.0.0.1:{server.server_port}/v1/jobs/{jid}/artifacts/'+urllib.parse.quote(path)
   with urllib.request.urlopen(urllib.request.Request(url,headers={'Authorization':'Bearer '+token}),timeout=5) as response:
    self.assertEqual('video/mp4',response.headers['Content-Type']);return response.read()
  try:
   self.assertEqual(b'movie',fetch(name))
   (self.jobs.root/jid/'work'/name).write_bytes(b'other')
   with self.assertRaises(urllib.error.HTTPError) as err:fetch(name)
   self.assertEqual(400,err.exception.code)
  finally:server.shutdown();server.server_close();thread.join(2)
 def test_http_requires_token_and_rejects_browser_origin(self):
  token='fake-pairing-token-12345678901234567890';server=ThreadingHTTPServer(('127.0.0.1',0),runner.make_handler(self.jobs,token));thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start();base=f'http://127.0.0.1:{server.server_port}'
  def req(path,method='GET',data=None,auth=True,origin=False):
   headers={'Content-Type':'application/json'}
   if auth:headers['Authorization']='Bearer '+token
   if origin:headers['Origin']='https://untrusted.invalid'
   request=urllib.request.Request(base+path,data=json.dumps(data).encode() if data else None,headers=headers,method=method)
   with urllib.request.urlopen(request,timeout=5) as r:return json.load(r)
  try:
   for auth,origin in ((False,False),(True,True)):
    with self.assertRaises(urllib.error.HTTPError) as e:req('/v1/health',auth=auth,origin=origin)
    self.assertEqual(401,e.exception.code)
   health=req('/v1/health');self.assertEqual(1,health['protocol']);self.assertEqual(runner.RUNNER_VERSION,health['runner_version']);jid=str(uuid.uuid4());path='/v1/jobs/'+jid;req(path,'POST',self.data());self.wait(jid);self.assertEqual('COMPLETED',req(path)['state']);self.assertEqual('COMPLETED',req(path,'DELETE')['state'])
  finally:server.shutdown();server.server_close();thread.join(2)

 def test_crlf_command_and_isolated_home_tmpdir(self):
  cmd='printf "HOME=%s\\nTMP=%s\\n" "$HOME" "$TMPDIR"\r\npython3 -c "import os; print(os.environ.get(\'PYTHONUNBUFFERED\'))"\r\n'
  jid=self.start(self.data(command=cmd));d=self.wait(jid)
  self.assertEqual('COMPLETED',d['state']);self.assertEqual(0,d['exit_code'])
  lines=d['output'].strip().splitlines()
  home_path=Path(lines[0].split('=',1)[1]);tmp_path=Path(lines[1].split('=',1)[1])
  self.assertNotEqual(home_path,tmp_path);self.assertEqual('home',home_path.name);self.assertEqual('tmp',tmp_path.name)
  self.assertEqual(0o700,stat.S_IMODE(home_path.stat().st_mode));self.assertEqual(0o700,stat.S_IMODE(tmp_path.stat().st_mode))
  self.assertEqual('1',lines[2])
 def test_full_output_log_truncation_and_unicode_bytes(self):
  jid=self.start(self.data(command="python3 -c 'print(\"START-\" + \"a\"*130000 + \"-END\")'"))
  d=self.wait(jid)
  self.assertEqual('COMPLETED',d['state']);self.assertTrue(d['output_truncated']);self.assertLessEqual(len(d['output']),runner.MAX_OUTPUT)
  log_path=self.jobs.root/jid/'output.log';raw=log_path.read_bytes()
  self.assertEqual(0o600,stat.S_IMODE(log_path.stat().st_mode));self.assertEqual(len(raw),d['output_bytes'])
  self.assertTrue(raw.startswith(b'START-'));self.assertTrue(raw.endswith(b'-END\n'))
  exact=self.start(self.data(command=f"python3 -c 'import sys; sys.stdout.write(\"x\"*{runner.MAX_OUTPUT})'"))
  de=self.wait(exact)
  self.assertFalse(de['output_truncated']);self.assertEqual(runner.MAX_OUTPUT,de['output_bytes'])
  uni=self.start(self.data(command="python3 -c 'import sys; sys.stdout.write(\"中文测试\"*10)'"))
  du=self.wait(uni)
  self.assertEqual(len(('中文测试'*10).encode('utf-8')),du['output_bytes']);self.assertFalse(du['output_truncated'])
 def test_legacy_job_json_without_new_fields_remains_readable(self):
  jid=str(uuid.uuid4());folder=self.jobs.root/jid;folder.mkdir(mode=0o700)
  legacy={'job_id':jid,'state':'COMPLETED','command':'true','directory':'.','timeout_seconds':5,'fingerprint':'abc','snapshot_sha256':'0'*64,'output':'ok','exit_code':0,'artifacts':[],'created':1.0}
  (folder/'job.json').write_text(json.dumps(legacy))
  view=self.jobs.view(jid)
  self.assertEqual('ok',view['output']);self.assertNotIn('output_bytes',view);self.assertNotIn('output_truncated',view)
 def test_gradle_build_noise_is_not_a_delivery(self):
  root='nested/project/app/build/intermediates/packaged_res/debug'
  files=[root+'/R.jar',root+'/classes.jar',root+'/assets.zip',root+'/icon.png',
         'nested/core/build/libs/core.jar','nested/gradle/wrapper/gradle-wrapper.jar',
         'dist/app-release.apk','dist/project.zip','preview.png']
  command='; '.join(f'mkdir -p {Path(p).parent}; echo ok > {p}' for p in files)
  data=self.data(command=command)
  d=self.wait(self.start(data))
  self.assertEqual('COMPLETED',d['state'])
  self.assertEqual(files[-3:],[a['path'] for a in d['artifacts']])
  data=self.data(command=command)
  data['save_outputs']=[files[0],files[3]]
  d=self.wait(self.start(data))
  self.assertEqual('COMPLETED',d['state'])
  self.assertEqual([files[0],files[3],'preview.png'],[a['path'] for a in d['artifacts']])
 def test_resource_images_require_explicit_selection(self):
  res='nested/app/src/main/res/drawable-nodpi'
  data=self.data(command=f'mkdir -p {res}; echo a > {res}/icon.png; echo b > {res}/pick.png; echo c > preview.png')
  data['save_outputs']=[res+'/pick.png']
  d=self.wait(self.start(data))
  self.assertEqual('COMPLETED',d['state'])
  self.assertEqual([res+'/pick.png','preview.png'],[a['path'] for a in d['artifacts']])
 def test_save_outputs_keystore_and_existing_artifact_dedup(self):
  data=self.data(
   files={'existing.zip':'old','debug.keystore':'ks-bytes'},
   command='printf new-report > report.bin; printf new-apk > app.apk',
  )
  data['save_outputs']=['report.bin','app.apk']
  d=self.wait(self.start(data))
  self.assertEqual('COMPLETED',d['state'])
  paths=[a['path'] for a in d['artifacts']]
  self.assertIn('report.bin',paths)
  self.assertIn('app.apk',paths)
  self.assertNotIn('existing.zip',paths)
  with self.assertRaises(ValueError):
   bad=self.data();bad['save_outputs']=['../escape.bin'];self.start(bad)
  with self.assertRaises(ValueError):
   bad=self.data(entries=[('secret.pem','x',stat.S_IFREG)]);self.start(bad)
  self.assertEqual(900,runner.DEFAULT_TIMEOUT_SECONDS)
  ext_jobs=runner.Jobs(Path(self.temp.name)/'ext_jobs',reject_keystores=True)
  try:
   for ks in ('debug.keystore','release.jks','debug.keystore.bin'):
    with self.assertRaises(ValueError):
     ext_jobs.create(str(uuid.uuid4()),self.data(files={ks:'ks'}))
  finally:
   ext_jobs.close()

if __name__=='__main__':unittest.main()
