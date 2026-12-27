#!/usr/bin/env python3
"""User-operated coding runner. Each approved job runs once in its own candidate copy.
A working directory is not an OS sandbox: use a dedicated user/container for untrusted code.
No Android UI, ADB, API keys, package installation or persistent shell is required by this server.
"""
import argparse,base64,hashlib,hmac,io,json,os,re,secrets,selectors,shutil,signal,stat,subprocess,threading,time,zipfile
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from urllib.parse import unquote,quote
from contextlib import contextmanager,ExitStack
import codecs
import mimetypes
from pathlib import Path,PurePosixPath

import tempfile

MAX_EXPANDED=512*1024*1024
MAX_ZIP=MAX_EXPANDED+16*1024*1024
MAX_FILES=100_000
MAX_METADATA=4*1024*1024
MAX_JSON=96*1024*1024  # compatibility with v1 JSON clients only
SNAPSHOT_TYPE='application/vnd.andcode.snapshot'
DISK_RESERVE=256*1024*1024
RUNNER_VERSION='1.4.6'
MAX_OUTPUT=128000
MAX_LOG_BYTES=64*1024*1024
STORE_INTERVAL=0.25
MAX_ARTIFACT=128*1024*1024
DEFAULT_TIMEOUT_SECONDS=900
MAX_TIMEOUT_SECONDS=7200
RETAIN_MAX_BYTES=1024*1024*1024
RETAIN_MAX_AGE_SECONDS=3*24*3600
RETAIN_KEEP_RECENT=2
RETAIN_MAX_JOBS=12
PAYLOAD_NAMES=('work','home','tmp','output.log','command.sh')
# JARs (including R.jar, classes.jar and the Gradle wrapper) require save_outputs.
ARTIFACT_EXTENSIONS={'.apk','.aab','.zip','.whl'}
BUILD_FILES=re.compile(r'(?:^|/)(?:build/(?:intermediates|tmp|generated|kotlin|reports|test-results|outputs/native-debug-symbols)|\.gradle|gradle/wrapper|src/[^/]+/res)/',re.I)
MEDIA_EXTENSIONS={'.jpe','.jfif','.png','.jpg','.jpeg','.webp','.gif','.bmp','.heic','.heif','.avif','.mp4','.mov','.m4v','.webm','.mkv','.3gp','.avi','.mpeg','.mpg','.3gpp'}
TERMINAL={'COMPLETED','FAILED','CANCELLED','TIMED_OUT','INTERRUPTED'}
ID=re.compile(r'^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$')
def is_keystore(name):
 n=name.lower()
 return n.endswith(('.keystore','.jks')) or '.keystore.' in n or '.jks.' in n

def unsafe(name,reject_keystores=False):
 n=name.lower()
 if reject_keystores and is_keystore(n):return True
 return n in {'.git','.ssh','.aws','.gnupg','.config','.local','.npmrc','.netrc','id_rsa','id_ed25519','credentials','credentials.json','local.properties'} or ((n=='.env' or n.startswith('.env.')) and n not in {'.env.example','.env.sample','.env.template'}) or n.endswith(('.pem','.key','.p12','.pfx'))

def safe_parts(path,reject_keystores=False):
 if not isinstance(path,str) or not path or len(path)>2048 or path.startswith('/') or '\\' in path or any(ord(c)<32 or 127<=ord(c)<160 or 0x202a<=ord(c)<=0x202e or 0x2066<=ord(c)<=0x2069 for c in path):raise ValueError('unsafe path')
 parts=path.split('/')
 if any(p in {'','..','.'} or unsafe(p,reject_keystores=reject_keystores) for p in parts):raise ValueError('unsafe path')
 return parts
def atomic_json(path,value):
 tmp=path.with_suffix('.tmp');tmp.write_text(json.dumps(value,ensure_ascii=False));os.replace(tmp,path)

def write_secret_file(path,text):
 path=Path(path)
 path.parent.mkdir(parents=True,exist_ok=True)
 tmp=path.parent/f'.{path.name}.{secrets.token_hex(6)}.tmp'
 fd=os.open(tmp,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
 try:
  try:os.fchmod(fd,0o600)
  except OSError:pass
  with os.fdopen(fd,'w',encoding='utf-8') as f:f.write(text)
  os.replace(tmp,path)
  try:os.chmod(path,0o600)
  except OSError:pass
 except Exception:
  try:os.unlink(tmp)
  except OSError:pass
  raise

class Jobs:
 def __init__(self,root,reject_keystores=False):
  self.root=Path(root).resolve();self.root.mkdir(parents=True,exist_ok=True,mode=0o700)
  self.reject_keystores=bool(reject_keystores)
  self.lock=threading.RLock();self.items={};self.processes={};self.threads={};self.last_store={}
  self.active_reads={}
  for p in self.root.glob('*/job.json'):
   try:
    d=json.loads(p.read_text())
    if d['state'] not in TERMINAL:d.update(state='INTERRUPTED',output=d.get('output','')+'\n运行端重启，命令结果未知；没有重放。');atomic_json(p,d)
   except (ValueError,KeyError,OSError):pass
  self.prune()
 def lookup(self,jid):
  if jid in self.items:return self.items[jid]
  path=self.root/jid/'job.json'
  if not path.exists():return None
  return json.loads(path.read_text())
 def store(self,jid,d):
  folder=self.root/jid;folder.mkdir(exist_ok=True,mode=0o700);atomic_json(folder/'job.json',d)
  if d['state'] in TERMINAL and jid not in self.threads:self.items.pop(jid,None)
  else:self.items[jid]=d
 def view(self,jid):
  if not ID.fullmatch(jid):raise ValueError('invalid job id')
  with self.lock:
   d=self.lookup(jid)
   if d is None:raise KeyError(jid)
   return dict(d)
 def create(self,jid,data,archive=None):
  if not isinstance(data,dict):raise ValueError('invalid job metadata')
  if not ID.fullmatch(jid):raise ValueError('invalid job id')
  command=data.get('command');directory=data.get('directory','.');raw_timeout=data.get('timeout_seconds')
  if not isinstance(command,str) or not command.strip() or '\0' in command:raise ValueError('invalid command')
  if raw_timeout is None or raw_timeout==0:timeout=DEFAULT_TIMEOUT_SECONDS
  elif type(raw_timeout) is not int or raw_timeout<0 or raw_timeout>MAX_TIMEOUT_SECONDS:raise ValueError(f'timeout must be between 1 and {MAX_TIMEOUT_SECONDS}')
  else:timeout=raw_timeout
  if directory!='.':safe_parts(directory)
  raw_outputs=data.get('save_outputs')
  save_outputs=[]
  if raw_outputs is not None:
   if not isinstance(raw_outputs,list) or len(raw_outputs)>32:raise ValueError('invalid save_outputs')
   for item in raw_outputs:
    safe_parts(item)
    if item not in save_outputs:save_outputs.append(item)
  digest=data.get('snapshot_sha256','')
  if not re.fullmatch('[a-f0-9]{64}',digest):raise ValueError('invalid snapshot digest')
  fp_parts=[command,directory,timeout,digest]
  if save_outputs:fp_parts.append(save_outputs)
  fingerprint=hashlib.sha256(json.dumps(fp_parts,separators=(',',':')).encode()).hexdigest()
  with self.lock:
   old=self.lookup(jid)
   if old is not None:
    if old.get('fingerprint')!=fingerprint:raise ValueError('job id already used; command was not replayed')
    return dict(old)
   if any(d['state'] not in TERMINAL for d in self.items.values()):raise ValueError('another job is active; wait or cancel it')
   if archive is None:
    archive=io.BytesIO(base64.b64decode(data.get('snapshot_zip',''),validate=True))
   if archive.seek(0,os.SEEK_END)>MAX_ZIP:raise ValueError('snapshot size limit')
   archive.seek(0)
   if hashlib.file_digest(archive,'sha256').hexdigest()!=digest:raise ValueError('snapshot mismatch')
   archive.seek(0)
   folder=self.root/jid;folder.mkdir(mode=0o700);work=folder/'work';work.mkdir()
   try:
    with zipfile.ZipFile(archive) as z:
     entries=z.infolist()
     expanded=sum(i.file_size for i in entries)
     if len(entries)>MAX_FILES or expanded>MAX_EXPANDED:raise ValueError('expanded snapshot limit')
     if shutil.disk_usage(self.root).free<expanded+DISK_RESERVE:
      self.prune(protect={jid},max_bytes=0,max_age=0,keep_recent=1,max_jobs=1)
     if shutil.disk_usage(self.root).free<expanded+DISK_RESERVE:raise ValueError('insufficient disk for expanded snapshot')
     names=set();inputs={};remaining=MAX_EXPANDED
     for i in entries:
      parts=safe_parts(i.filename,reject_keystores=self.reject_keystores)
      mode=i.external_attr>>16
      if i.is_dir() or stat.S_ISLNK(mode) or (stat.S_IFMT(mode) not in (0,stat.S_IFREG)) or i.filename in names:raise ValueError('invalid or duplicate archive member')
      names.add(i.filename);target=work.joinpath(*parts);target.parent.mkdir(parents=True,exist_ok=True)
      with z.open(i) as src,target.open('xb') as dst:
       size=0;digest_input=hashlib.sha256()
       while chunk:=src.read(32768):
        size+=len(chunk);remaining-=len(chunk)
        if remaining<0 or size>i.file_size:raise ValueError('expanded member limit')
        dst.write(chunk);digest_input.update(chunk)
       if target.suffix.lower() in MEDIA_EXTENSIONS or target.suffix.lower() in ARTIFACT_EXTENSIONS:inputs[i.filename]=digest_input.hexdigest()
      target.chmod(0o700 if target.name in {'gradlew','mvnw'} or target.suffix=='.sh' else 0o600)
    cwd=work if directory=='.' else work.joinpath(*safe_parts(directory))
    if not cwd.is_dir():raise ValueError('command directory does not exist in candidate copy')
    d={'job_id':jid,'state':'QUEUED','command':command,'directory':directory,'timeout_seconds':timeout,'fingerprint':fingerprint,'snapshot_sha256':digest,'output':'','output_bytes':0,'output_truncated':False,'exit_code':None,'artifacts':[],'created':time.time()}
    self.store(jid,d)
    thread=threading.Thread(target=self.run,args=(jid,cwd,inputs,save_outputs),daemon=True);self.threads[jid]=thread;thread.start()
    return dict(d)
   except Exception:
    shutil.rmtree(folder,ignore_errors=True);raise
 def append_log(self,jid,data):
  if not data:return
  path=self.root/jid/'output.log'
  fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_APPEND,0o600)
  try:
   size=os.fstat(fd).st_size
   room=MAX_LOG_BYTES-size
   if room>0:os.write(fd,data[:room])
  finally:os.close(fd)
 def append(self,jid,text,raw_bytes=None,force_store=False):
  data=raw_bytes if raw_bytes is not None else (text.encode('utf-8',errors='replace') if text else b'')
  if data:self.append_log(jid,data)
  with self.lock:
   d=self.items[jid]
   if data:d['output_bytes']=d.get('output_bytes',0)+len(data)
   if text:
    combined=d['output']+text
    if len(combined)>MAX_OUTPUT:
     d['output']=combined[-MAX_OUTPUT:];d['output_truncated']=True
    else:d['output']=combined
   now=time.monotonic()
   if force_store or now-self.last_store.get(jid,0.0)>=STORE_INTERVAL:
    self.store(jid,d);self.last_store[jid]=now
 def run(self,jid,cwd,inputs,save_outputs=()):
  process=None;reason=None;sel=None
  try:
   with self.lock:
    d=self.items[jid]
    if d['state'] in TERMINAL:return
    folder=self.root/jid;home=folder/'home';tmp=folder/'tmp'
    home.mkdir(mode=0o700,exist_ok=True);home.chmod(0o700)
    tmp.mkdir(mode=0o700,exist_ok=True);tmp.chmod(0o700)
    log_fd=os.open(folder/'output.log',os.O_WRONLY|os.O_CREAT|os.O_APPEND,0o600);os.close(log_fd)
    env={'PATH':os.environ.get('PATH','/usr/local/bin:/usr/bin:/bin'),'HOME':str(home),'TMPDIR':str(tmp),'LANG':'C.UTF-8','TERM':'dumb','CI':'1','GIT_TERMINAL_PROMPT':'0','PYTHONUNBUFFERED':'1'}
    for k in ('JAVA_HOME','ANDROID_HOME','ANDROID_SDK_ROOT','GRADLE_USER_HOME'):
     if k in os.environ:env[k]=os.environ[k]
    # Use a script rather than an argv string so large generated commands work as well.
    script=folder/'command.sh'
    script.write_text(d['command'].replace('\r\n','\n').replace('\r','\n'),encoding='utf-8')
    process=subprocess.Popen(['/bin/sh',str(script)],stdin=subprocess.DEVNULL,cwd=cwd,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,start_new_session=True)
    self.processes[jid]=process;d['state']='RUNNING';self.store(jid,d);self.last_store[jid]=time.monotonic();deadline=time.monotonic()+d['timeout_seconds'] if d['timeout_seconds'] else None
   decoder=codecs.getincrementaldecoder('utf8')('replace');sel=selectors.DefaultSelector();sel.register(process.stdout,selectors.EVENT_READ);exited_at=None
   stop_at=None
   while True:
    with self.lock:cancelled=self.items[jid]['state']=='CANCELLED'
    now=time.monotonic()
    if cancelled or (deadline is not None and now>=deadline):
     reason='CANCELLED' if cancelled else 'TIMED_OUT'
     if stop_at is None:
      self.kill(process)
      stop_at=now
     elif now-stop_at>=5 and process.poll() is None:break
    ready=sel.select(.1)
    for key,_ in ready:
     chunk=os.read(key.fileobj.fileno(),8192)
     if chunk:self.append(jid,decoder.decode(chunk),raw_bytes=chunk)
     else:sel.unregister(key.fileobj)
    # Kill background descendants even after their parent shell exits.
    if process.poll() is not None:
     self.kill(process)
     if exited_at is None:exited_at=time.monotonic()
     if not sel.get_map() or time.monotonic()-exited_at>=1:break
   sel.close();sel=None;code=process.poll()
   if code is None:
    with self.lock:
     d=self.items[jid];d.update(state=d['state'] if d['state']=='CANCELLED' else reason or 'FAILED',finished=time.time());self.store(jid,d)
    return
   if tail:=decoder.decode(b'',final=True):self.append(jid,tail,raw_bytes=b'')
   artifacts=[];seen_artifacts=set();work=self.root/jid/'work'
   # Do not attach existing project images or let a folder of frames crowd out the movie.
   if (self.root/jid).is_symlink() or work.is_symlink():raise ValueError('invalid work directory')
   for relative in save_outputs:
    try:
     safe_parts(relative)
     with self.open_file(jid,relative) as artifact:
      size=os.fstat(artifact.fileno()).st_size
      if size>MAX_ARTIFACT:continue
      artifact_hash=hashlib.file_digest(artifact,'sha256').hexdigest()
     if relative not in seen_artifacts:
      seen_artifacts.add(relative)
      artifacts.append({'path':relative,'bytes':size,'sha256':artifact_hash})
    except (ValueError,OSError):pass
   # Explicit output lists replace implicit packages. Still discover media previews.
   for extensions in ((MEDIA_EXTENSIONS,) if save_outputs else (ARTIFACT_EXTENSIONS,MEDIA_EXTENSIONS)):
    for base,dirs,files in os.walk(work,followlinks=False):
     dirs[:]=sorted(n for n in dirs if not Path(base,n).is_symlink() and not unsafe(n))
     for name in sorted(files,key=lambda n:(Path(n).suffix.lower() not in {'.mp4','.mov','.webm','.mkv','.m4v'},n)):
      p=Path(base,name)
      if p.suffix.lower() not in extensions:continue
      try:
       relative=p.relative_to(work).as_posix();safe_parts(relative)
       if relative in seen_artifacts or BUILD_FILES.search(relative):continue
       with self.open_file(jid,relative) as artifact:
        size=os.fstat(artifact.fileno()).st_size
        if size>MAX_ARTIFACT or (extensions is MEDIA_EXTENSIONS and not size):continue
        artifact_hash=hashlib.file_digest(artifact,'sha256').hexdigest()
       if inputs.get(relative)==artifact_hash:continue
       seen_artifacts.add(relative)
       artifacts.append({'path':relative,'bytes':size,'sha256':artifact_hash})
      except (ValueError,OSError):pass
   with self.lock:
    d=self.items[jid];d.update(state=('CANCELLED' if d['state']=='CANCELLED' else reason or ('COMPLETED' if code==0 else 'FAILED')),exit_code=code,artifacts=artifacts,finished=time.time());self.store(jid,d)
  except Exception as e:
   try:self.append(jid,'\n运行端错误：'+str(e),force_store=False)
   except Exception:pass
   with self.lock:
    d=self.items[jid];d.update(state='FAILED',finished=time.time());self.store(jid,d)
  finally:
   try:
    if sel is not None:
     try:sel.close()
     except OSError:pass
    if process:
     try:self.kill(process)
     except OSError:pass
     if process.stdout:
      try:process.stdout.close()
      except OSError:pass
     try:process.wait(timeout=5)
     except (subprocess.TimeoutExpired,OSError):pass
    try:self.prune(protect={jid})
    except Exception:pass
   finally:
    with self.lock:self.processes.pop(jid,None);self.threads.pop(jid,None);self.items.pop(jid,None);self.last_store.pop(jid,None)
 @staticmethod
 def kill(process):
  try:os.killpg(process.pid,signal.SIGKILL)
  except ProcessLookupError:pass
  except OSError:
   try:process.kill()
   except OSError:pass
 @contextmanager
 def open_file(self,jid,relative):
  if not ID.fullmatch(jid):raise ValueError('invalid job id')
  parts=safe_parts(relative)
  with ExitStack() as stack:
   parent=os.open(self.root,os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW);stack.callback(os.close,parent)
   for part in [jid,'work',*parts[:-1]]:
    parent=os.open(part,os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW,dir_fd=parent);stack.callback(os.close,parent)
   fd=os.open(parts[-1],os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=parent)
   with os.fdopen(fd,'rb') as f:
    if not stat.S_ISREG(os.fstat(fd).st_mode):raise ValueError('not a regular file')
    yield f
 @staticmethod
 def _payload_bytes(folder):
  total=0
  for name in PAYLOAD_NAMES:
   target=folder/name
   try:
    st=target.lstat()
   except OSError:continue
   if stat.S_ISLNK(st.st_mode):continue
   if stat.S_ISREG(st.st_mode):total+=st.st_size
   elif stat.S_ISDIR(st.st_mode):
    for base,dirs,files in os.walk(target,followlinks=False):
     dirs[:]=[d for d in dirs if not Path(base,d).is_symlink()]
     for fn in files:
      try:
       fst=(Path(base)/fn).lstat()
       if stat.S_ISREG(fst.st_mode):total+=fst.st_size
      except OSError:pass
  return total
 @staticmethod
 def _remove_no_follow(target):
  try:st=target.lstat()
  except OSError:return False
  if stat.S_ISLNK(st.st_mode) or not stat.S_ISDIR(st.st_mode):
   try:target.unlink();return True
   except OSError:return False
  # Only change directories being deleted; never chmod files or symlink targets.
  for base,dirs,files in os.walk(target,topdown=True,followlinks=False):
   try:
    directory=Path(base)
    mode=directory.lstat().st_mode
    if not stat.S_ISDIR(mode):dirs[:]=[];continue
    if mode&0o700!=0o700:os.chmod(directory,mode|0o700,follow_symlinks=False)
   except (OSError,NotImplementedError):pass
  for base,dirs,files in os.walk(target,topdown=False,followlinks=False):
   for fn in files:
    try:(Path(base)/fn).unlink()
    except OSError:pass
   for dn in dirs:
    p=Path(base)/dn
    try:
     if p.is_symlink():p.unlink()
     else:p.rmdir()
    except OSError:pass
  try:target.rmdir();return True
  except OSError:return False
 def prune(self,protect=(),max_bytes=RETAIN_MAX_BYTES,max_age=RETAIN_MAX_AGE_SECONDS,keep_recent=RETAIN_KEEP_RECENT,max_jobs=RETAIN_MAX_JOBS):
  now=time.time()
  protected=set(protect)
  with self.lock:
   entries=[]
   total_bytes=0
   unpruned_count=0
   for folder in self.root.iterdir():
    jid=folder.name
    if not ID.fullmatch(jid):continue
    try:
     if folder.is_symlink() or not folder.is_dir():continue
    except OSError:continue
    meta_path=folder/'job.json'
    d=None
    try:
     if meta_path.is_file() and not meta_path.is_symlink() and meta_path.stat().st_size<=512*1024:
      parsed=json.loads(meta_path.read_text())
      if isinstance(parsed,dict):d=parsed
    except (ValueError,OSError):d=None
    state=d.get('state') if isinstance(d,dict) else None
    active=jid in self.threads or jid in self.processes or self.active_reads.get(jid,0)>0 or state not in TERMINAL
    size=self._payload_bytes(folder)
    if size<=0:continue
    unpruned_count+=1
    total_bytes+=size
    if active or jid in protected:continue
    ts=(d.get('finished') or d.get('created')) if isinstance(d,dict) else None
    if not isinstance(ts,(int,float)):
     try:ts=folder.stat().st_mtime
     except OSError:ts=0.0
    entries.append((float(ts),jid,folder,d,size))
   entries.sort(key=lambda item:item[0])
   pruned_jobs=0;freed_bytes=0
   for index,(ts,jid,folder,d,size) in enumerate(entries):
    remaining_after=unpruned_count-pruned_jobs
    newest_unprotected=(index==len(entries)-1) and not protected
    over_budget=total_bytes>max_bytes
    over_age=max_age>=0 and (now-ts)>max_age
    over_count=max_jobs>=0 and remaining_after>max_jobs
    if keep_recent<=0:
     should_prune=True
    elif remaining_after<=keep_recent:
     should_prune=over_budget and not newest_unprotected
    else:
     should_prune=over_budget or over_age or over_count
    if not should_prune:continue
    attempted=False
    for name in PAYLOAD_NAMES:
     if self._remove_no_follow(folder/name):attempted=True
    after=self._payload_bytes(folder)
    actual_freed=max(0,size-after)
    if attempted and (after==0 or actual_freed>0):
     if isinstance(d,dict):
      guard={k:d[k] for k in ('job_id','fingerprint','state','exit_code','created','finished') if k in d}
      guard['pruned']=True;guard['pruned_at']=now
      try:atomic_json(folder/'job.json',guard)
      except OSError:pass
     pruned_jobs+=1;freed_bytes+=actual_freed;total_bytes=max(0,total_bytes-actual_freed)
   return {'pruned_jobs':pruned_jobs,'freed_bytes':freed_bytes,'remaining_bytes':total_bytes}
 @contextmanager
 def artifact(self,jid,relative):
  with self.lock:
   d=self.view(jid);safe_parts(relative)
   if d.get('pruned'):raise KeyError('job artifacts were pruned')
   record=next((a for a in d.get('artifacts',[]) if a.get('path')==relative),None)
   if d['state'] not in TERMINAL or record is None:raise KeyError(relative)
   self.active_reads[jid]=self.active_reads.get(jid,0)+1
  try:
   with self.open_file(jid,relative) as f:
    size=os.fstat(f.fileno()).st_size
    if size>MAX_ARTIFACT or size!=record['bytes'] or hashlib.file_digest(f,'sha256').hexdigest()!=record['sha256']:
     raise ValueError('artifact changed or failed integrity check')
    f.seek(0);yield f,size
  finally:
   with self.lock:
    left=self.active_reads.get(jid,1)-1
    if left<=0:self.active_reads.pop(jid,None)
    else:self.active_reads[jid]=left
 def cancel(self,jid):
  if not ID.fullmatch(jid):raise ValueError('invalid job id')
  with self.lock:
   d=self.lookup(jid) or {'job_id':jid,'output':'','exit_code':None,'artifacts':[]}
   if d.get('state') not in TERMINAL:d['state']='CANCELLED';self.store(jid,d)
   if jid in self.processes:self.kill(self.processes[jid])
   return dict(d)
 def close(self):
  with self.lock:
   for jid in list(self.items):
    if self.items[jid]['state'] not in TERMINAL:self.cancel(jid)
   threads=list(self.threads.values())
  for thread in threads:thread.join(timeout=5)
def receive_snapshot(jobs,jid,stream,size):
 # v1 extension: uint32 big-endian metadata length, UTF-8 JSON, raw ZIP bytes.
 if not 4<size<=4+MAX_METADATA+MAX_ZIP:raise ValueError('request size limit')
 def read_exact(n):
  data=stream.read(n)
  if len(data)!=n:raise ValueError('incomplete snapshot')
  return data
 length=int.from_bytes(read_exact(4),'big')
 remaining=size-4-length
 if not 0<length<=MAX_METADATA or not 0<remaining<=MAX_ZIP:raise ValueError('snapshot length limit')
 meta=json.loads(read_exact(length).decode('utf-8'))
 if not isinstance(meta,dict) or 'snapshot_zip' in meta:raise ValueError('invalid metadata')
 if shutil.disk_usage(jobs.root).free<remaining+DISK_RESERVE:
  jobs.prune(max_bytes=0,max_age=0,keep_recent=1,max_jobs=1)
 if shutil.disk_usage(jobs.root).free<remaining+DISK_RESERVE:raise ValueError('insufficient upload space')
 with tempfile.TemporaryFile(dir=jobs.root) as archive:
  while remaining:
   chunk=read_exact(min(65536,remaining));archive.write(chunk);remaining-=len(chunk)
  return jobs.create(jid,meta,archive)

def make_handler(jobs,token):
 uploads=threading.BoundedSemaphore(1)
 class Handler(BaseHTTPRequestHandler):
  def setup(self):
   super().setup();self.connection.settimeout(20)
  def log_message(self,*args):pass
  def handle_request(self):
   if self.headers.get('Origin') or not hmac.compare_digest(self.headers.get('Authorization',''),'Bearer '+token):return self.answer(401,{'error':'unauthorized'})
   try:
    path=self.path.split('?')[0]
    if self.command=='GET' and path=='/v1/health':return self.answer(200,{'service':'andcode-runner','protocol':1,'runner_version':RUNNER_VERSION,'stream_snapshot':True,'max_expanded':MAX_EXPANDED,'tools':[n for n in ('git','python3','node','npm','java','javac','gradle','mvn','make','gcc','cargo','go') if shutil.which(n)]})
    artifact_match=re.fullmatch(r'/v1/jobs/([a-f0-9-]{36})/artifacts/(.+)',path)
    if artifact_match and self.command=='GET':
     relative=unquote(artifact_match[2],errors='strict')
     with jobs.artifact(artifact_match[1],relative) as (stream,size):
      name=PurePosixPath(relative).name
      self.send_response(200);self.send_header('Content-Type',mimetypes.guess_type(name)[0] or 'application/octet-stream')
      self.send_header('Content-Length',str(size));self.send_header('Cache-Control','no-store')
      self.send_header('Content-Disposition',"attachment; filename*=UTF-8''"+quote(name,safe=''));self.end_headers()
      try:
       while size and (chunk:=stream.read(min(65536,size))):self.wfile.write(chunk);size-=len(chunk)
      except OSError:self.close_connection=True
     return
    if self.command=='POST' and path=='/v1/jobs/prune':
     keep_recent=0
     size=int(self.headers.get('Content-Length','0') or '0')
     if size>0:
      if size>65536:raise ValueError('request size limit')
      payload=json.loads(self.rfile.read(size).decode('utf-8'))
      if isinstance(payload,dict) and isinstance(payload.get('keep_recent'),int) and payload['keep_recent']>=0:
       keep_recent=payload['keep_recent']
     return self.answer(200,jobs.prune(max_bytes=0,max_age=0,keep_recent=keep_recent,max_jobs=keep_recent))
    m=re.fullmatch(r'/v1/jobs/([a-f0-9-]{36})',path)
    if not m:return self.answer(404,{'error':'not found'})
    jid=m[1]
    if self.command=='GET':result=jobs.view(jid)
    elif self.command=='DELETE':result=jobs.cancel(jid)
    elif self.command=='POST':
     if not uploads.acquire(blocking=False):return self.answer(409,{'error':'snapshot upload in progress'})
     try:
      self.connection.settimeout(120)
      size=int(self.headers.get('Content-Length','0'))
      kind=self.headers.get_content_type()
      if kind==SNAPSHOT_TYPE:
       result=receive_snapshot(jobs,jid,self.rfile,size)
      elif kind=='application/json':
       if not 0<size<MAX_JSON:raise ValueError('request size limit')
       result=jobs.create(jid,json.loads(self.rfile.read(size)))
      else:raise ValueError('snapshot or JSON required')
     finally:uploads.release()
    else:return self.answer(405,{'error':'method not allowed'})
    result.pop("command",None)
    return self.answer(200,result)
   except KeyError:return self.answer(404,{'error':'unknown job'})
   except (ValueError,zipfile.BadZipFile,OSError) as e:return self.answer(400,{'error':str(e)[:500]})
   except Exception:return self.answer(500,{'error':'runner internal error'})
  def answer(self,code,obj):
   self.close_connection=True
   body=json.dumps(obj,ensure_ascii=False).encode();self.send_response(code);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(body)));self.send_header('Connection','close');self.end_headers()
   try:self.wfile.write(body)
   except (BrokenPipeError,ConnectionResetError):pass
  do_GET=do_POST=do_DELETE=handle_request
 return Handler

def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('--root',type=Path,default=Path.home()/'.andcode-runner');p.add_argument('--host',default='127.0.0.1');p.add_argument('--port',type=int,default=8765);p.add_argument('--allow-remote',action='store_true');p.add_argument('--pairing-file',type=Path)
 a=p.parse_args()
 if a.host not in {'127.0.0.1','::1','localhost'} and not a.allow_remote:p.error('remote bind requires --allow-remote and your own HTTPS reverse proxy')
 a.root.mkdir(parents=True,exist_ok=True,mode=0o700)
 try:os.chmod(a.root,0o700)
 except OSError:pass
 token_file=a.root/'token'
 if not token_file.exists():write_secret_file(token_file,secrets.token_urlsafe(40))
 else:
  try:os.chmod(token_file,0o600)
  except OSError:pass
 token=token_file.read_text().strip()
 jobs=Jobs(a.root/'jobs',reject_keystores=a.allow_remote);server=ThreadingHTTPServer((a.host,a.port),make_handler(jobs,token));server.daemon_threads=True
 if a.pairing_file:write_secret_file(a.pairing_file,json.dumps({'url':f'http://127.0.0.1:{server.server_port}','token':token},indent=2))
 print(f'AndCode runner listening on {a.host}:{a.port}; token file: {token_file}',flush=True)
 def stop(*_):threading.Thread(target=server.shutdown,daemon=True).start()
 signal.signal(signal.SIGTERM,stop);signal.signal(signal.SIGINT,stop)
 try:server.serve_forever()
 finally:jobs.close();server.server_close()
if __name__=='__main__':main()
