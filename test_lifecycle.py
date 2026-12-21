"""Private Fabric test runs. Assets travel by verified, same-volume rename, never links.
The process holding the family lease is the sole owner of its pool, compiler outputs,
fixed ports and latest-report files. This module never scans historical test folders.
"""
import contextlib
import functools
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import time
import uuid
import zipfile

ROOT = Path(__file__).resolve().parent
POLICY = ROOT / 'test-storage.json'
RUN_ID = re.compile(r"\d{8}T\d{6}-[a-f0-9]{12}")
TAG = 'ai-partner-managed/1'
MiB = 1 << 20

def digest(p):
    with p.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()

def atomic_json(path, data):
    tmp=path.with_name(path.name+'.'+uuid.uuid4().hex+'.tmp')
    with tmp.open('x',encoding='utf-8') as f:
        json.dump(data,f,ensure_ascii=False,indent=2)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp,path)

def copy_if_changed(src,dest):
    if dest.is_file() and src.stat().st_size==dest.stat().st_size and digest(src)==digest(dest):
        return
    temp=dest.with_name(dest.name+'.'+uuid.uuid4().hex+'.tmp')
    shutil.copyfile(src,temp)
    os.replace(temp,dest)

def private(root,p,allow_missing=False):
    # No symlinks, junctions, hard-linked files, alternate streams or '..' paths.
    if not p.is_relative_to(root) or p==root:
        raise ValueError('Path outside private tree: '+str(p))
    q=root
    for component in p.relative_to(root).parts:
        if component in ('.','..') or ':' in component:raise ValueError('Unsafe relative path')
        q=q/component
        try:s=q.lstat()
        except FileNotFoundError:
            if allow_missing:continue
            raise
        if (getattr(s,'st_file_attributes',0)&1024 or stat.S_ISLNK(s.st_mode)
                or (not stat.S_ISDIR(s.st_mode) and (not stat.S_ISREG(s.st_mode) or s.st_nlink!=1))):
            raise ValueError('Unexpected link, special file or mount: '+str(q))
    return p

def config():
    options=json.loads(POLICY.read_text(encoding='utf-8'))
    if not isinstance(options['keep_failed_runtime'],bool):raise ValueError('keep_failed_runtime must be boolean')
    for n in (options['recent_uncompressed'],options['lock_timeout_seconds'],*options['pool_mib'].values()):
        if type(n)!=int or n<0:raise ValueError('Storage limits must be nonnegative integers')
    return options

def storage(family):
    if family not in ('fabric1201','mc26'):raise ValueError(family)
    return ROOT/'fabric1201/build/managed' if family=='fabric1201' else ROOT/'build/managed'

@contextlib.contextmanager
def lease(family,timeout=None):
    # An OS lock is released on process death. Never break another agent's lock by age.
    base=private(ROOT,storage(family),True)
    base.mkdir(parents=True,exist_ok=True)
    end=time.monotonic()+(config()['lock_timeout_seconds'] if timeout is None else timeout)
    with private(ROOT,base/'owner.lock',True).open('a+b') as f:
        if os.name=='nt':
            import msvcrt
            def acquire():
                f.seek(0);msvcrt.locking(f.fileno(),msvcrt.LK_NBLCK,1)
        else:
            import fcntl
            def acquire():fcntl.flock(f,fcntl.LOCK_EX|fcntl.LOCK_NB)
        while True:
            try:acquire();break
            except OSError:
                if time.monotonic()>=end:raise TimeoutError(f'{family} is busy')
                time.sleep(.4)
        yield base

def serialized(family):
    def decorate(fn):
        @functools.wraps(fn)
        def call(*a,**kw):
            with lease(family):return fn(*a,**kw)
        return call
    return decorate

def reusable(rel):
    rel=rel.removeprefix('client/').removeprefix('server/')
    # Only external static inputs staged by us. Never pool project builds, secrets, saves or reports.
    name=Path(rel).name.lower()
    if rel.startswith(('mods/','.fabric/remappedJars/')) and name.endswith('.jar'):
        return not any(s in name for s in ('ai-partner','fixture','-probe'))
    if rel.startswith('resourcepacks/') and name.endswith('.jar'):return True
    # Figura rewrites its emoji index and textures during startup. Keep that cache private.
    if rel.startswith('shaderpacks/') and '/shaders/' in rel and name.endswith(
            ('.glsl','.fsh','.vsh','.csh','.properties','.lang')):return True
    return (rel.startswith(('kubejs/assets/','kubejs/data/','config/fancymenu/','config/customsplashscreen/',
                            'config/roughlyenoughitems/','resourcepacks/','shaderpacks/'))
            and name.endswith(('.ogg','.wav','.icns','.png','.jpg','.jpeg','.zip','.ttf','.otf','.webp'))
            and not name.startswith('utopia-zh-'))

def generated(rel):
    rel=rel.removeprefix('client/').removeprefix('server/')
    return (rel.startswith(('.fabric/processedMods/','.fabric/remappedJars/')) and rel.endswith('.jar')
            or rel.startswith('natives/') and rel.lower().endswith(('.dll','.dll.x')))

def tree_files(folder):
    def fail(error):raise error
    for root,dirs,files in os.walk(folder,onerror=fail):
        for name in dirs:private(folder,Path(root)/name)
        for name in files:yield private(folder,Path(root)/name)

class TestRun:
    """Use under lease(). Workloads always launch from an entirely new directory."""
    def __init__(self,family,suite,*,pin=False):
        if not re.fullmatch('[a-z0-9_-]+',suite):raise ValueError(suite)
        self.base=storage(family)
        self.suite=suite
        self.policy=config()
        self.pool=self.base/'pool'
        self.pin=pin or os.getenv('AI_PARTNER_PIN')=='1'
        self.quota=self.policy['pool_mib'][family]*MiB
        self.run=self.base/suite/(time.strftime('%Y%m%dT%H%M%S')+'-'+uuid.uuid4().hex[:12])
        self.info={'format':TAG,'suite':suite,'id':self.run.name,'pid':os.getpid(),'started':time.time(),
                   'pinned':self.pin,'status':'running','copied_bytes':0,'reused_bytes':0,
                   'returned_bytes':0,'discarded_bytes':0,'warnings':[]}
        self.inputs={}
        self.procs=[]

    def __enter__(self):
        private(ROOT,self.pool,True).mkdir(exist_ok=True,parents=True)
        private(ROOT,self.run,True).mkdir(parents=True,exist_ok=False)
        atomic_json(self.run/'lifecycle.json',self.info)
        print('Private test directory:',self.run,flush=True)
        return self

    def copy(self,src,dst):
        """Move an object out of the pool. The running game cannot modify the next run's copy."""
        private(ROOT,dst,True)
        rel=dst.relative_to(self.run).as_posix()
        if not reusable(rel):
            return shutil.copy2(src,dst)
        if dst.exists():raise FileExistsError(dst)
        size=src.stat().st_size
        sha=digest(src)
        cached=private(self.base,self.pool/sha,True)
        if cached.is_file() and cached.stat().st_size==size and digest(cached)==sha:
            cached.rename(dst)
            shutil.copystat(src,dst)
            self.info['reused_bytes']+=size
        else:
            shutil.copy2(src,dst)
            if digest(dst)!=sha:raise RuntimeError('Test input changed during copy: '+src.name)
            self.info['copied_bytes']+=size
        self.inputs[rel]=[sha,size]
        return str(dst)

    def copytree(self,src,dst):
        shutil.copytree(src,dst,copy_function=lambda a,b:self.copy(Path(a),Path(b)))

    def track(self,process):
        self.procs.append(process)
        return process

    def launch(self,*args,**kwargs):
        return self.track(subprocess.Popen(*args,**kwargs))

    def publish(self,path,report):
        # Preserve both the old snapshot and the per-run result. Never overwrite the only evidence.
        if os.getenv('AI_PARTNER_STAGING')=='1' and path.parent==ROOT/'dist':
            path=self.base.parent/'validation-dist'/path.name
            private(ROOT,path,True).parent.mkdir(exist_ok=True)
        if path.is_file():
            prev=path.read_bytes()
            old=self.base/'reports'/(path.stem+'-'+hashlib.sha256(prev).hexdigest()+'.json')
            private(ROOT,old,True).parent.mkdir(exist_ok=True)
            if not old.exists():old.write_bytes(prev)
            if old.read_bytes()!=prev:raise ValueError('Invalid prior report snapshot')
        atomic_json(self.run/'verification.json',report)
        atomic_json(path,report)

    def _trim(self):
        # Only touch known private files after every child has exited. Changes always win over reclaim.
        private(ROOT,self.run)
        private(ROOT,self.pool)
        used=sum(p.stat().st_size for p in self.pool.iterdir() if p.is_file())
        for rel,(sha,size) in self.inputs.items():
            path=private(self.run,self.run/rel,True)
            if not path.is_file() or path.stat().st_size!=size or digest(path)!=sha:
                self.info['warnings'].append('Input changed or removed: '+rel)
                continue
            cached=private(self.base,self.pool/sha,True)
            if not cached.exists() and used+size<=self.quota:
                path.rename(cached)
                used+=size
                self.info['returned_bytes']+=size
            else:
                path.unlink()
                self.info['discarded_bytes']+=size
        for name in ('.fabric','natives','client/.fabric','client/natives','server/.fabric','server/natives'):
            parent=private(self.run,self.run/name,True)
            if not parent.is_dir():continue
            for path in tree_files(parent):
                rel=path.relative_to(self.run).as_posix()
                if rel not in self.inputs and generated(rel):
                    n=path.stat().st_size
                    path.unlink()
                    self.info['discarded_bytes']+=n
        self.info['pool_bytes']=used

    def __exit__(self,kind,exc,tb):
        done=all(p.poll() is not None for p in self.procs)
        passed=kind is None and done and all(p.returncode==0 for p in self.procs)
        self.info.update(status=('passed' if passed else 'failed' if done else 'busy'),finished=time.time())
        if kind:self.info['exception']=kind.__name__
        with gzip.open(self.run/'staged-inputs.json.gz','wt',encoding='utf-8') as f:
            json.dump(self.inputs,f,ensure_ascii=False)
        self.info['pinned']=self.pin or (self.run/'KEEP').exists()
        if done and not self.info['pinned'] and (passed or not self.policy['keep_failed_runtime']):
            try:self._trim()
            except (ValueError,OSError) as error:
                self.info['warnings'].append(str(error))
        if passed and not self.info['pinned']:
            try:
                private(ROOT,self.run)
                catalog={p.relative_to(self.run).as_posix():digest(p) for p in payload(self.run)}
                with gzip.open(self.run/'payload.json.gz','wt',encoding='utf-8') as f:
                    json.dump(catalog,f,ensure_ascii=False)
            except (OSError,ValueError) as error:self.info['warnings'].append(str(error))
        atomic_json(self.run/'lifecycle.json',self.info)
        if passed:
            retire(self.run.parent,self.policy['recent_uncompressed'])
        print('Run',self.info['status'],'| reused %.1f MiB | returned %.1f MiB | removed %.1f MiB'%
              tuple(self.info[k]/MiB for k in ('reused_bytes','returned_bytes','discarded_bytes')),flush=True)
        if kind is None and not passed:raise RuntimeError('A test process did not exit cleanly')

def payload(run):
    for name in ('config','saves','world','kubejs','resourcepacks','shaderpacks','defaultconfigs','figura','moddata','data','fancymenu_data','quests_structures','patchouli_books','client/config','client/saves','server/config','server/world'):
        parent=private(run,run/name,True)
        if parent.is_dir():yield from tree_files(parent)

def retire(folder,recent):
    """Lossless cold storage for older, completed, unpinned runs of this suite only.
    Never sweep an old build directory or expire evidence by mtime. The newest run remains a seed.
    """
    if recent==0:return
    candidates=[]
    for path in folder.iterdir():
        if not RUN_ID.fullmatch(path.name):continue
        try:
            private(ROOT,path)
            state=json.loads(private(path,path/'lifecycle.json').read_text(encoding='utf-8'))
            if (isinstance(state,dict) and state['format']==TAG and state['id']==path.name and state['suite']==folder.name
                    and state['status']=='passed' and state['pinned'] is False and isinstance(state['warnings'],list)
                    and type(state.get('finished')) in (float,int) and state['finished']>0
                    and not (path/'KEEP').exists() and not (path/'evidence.zip').exists()):
                candidates.append((state['finished'],path,state['warnings']))
        except (KeyError,OSError,ValueError):continue
    for _,path,warnings in sorted(candidates,reverse=True)[recent:]:
        if warnings:continue  # Count the successful run but never archive its modified files.
        try:archive(path)
        except (OSError,ValueError,EOFError,zipfile.BadZipFile) as ex:
            print('Keeping original evidence:',path,ex,file=sys.stderr)

def archive(path):
    # Keep logs, results, screenshots, fixture JARs and input digests at their stable paths.
    # A .partial or a KEEP marker is a stop signal. An interrupted archive never triggers a sweep.
    private(ROOT,path)
    temp=path/'evidence.partial'
    dest=path/'evidence.zip'
    seal=private(path,path/'payload.json.gz')
    if temp.exists() or dest.exists() or (path/'KEEP').exists():return
    with gzip.open(seal,'rt',encoding='utf-8') as f:expected=json.load(f)
    items={p.relative_to(path).as_posix():p for p in payload(path)}
    if not items or not isinstance(expected,dict) or items.keys()!=expected.keys():return
    for k,p in items.items():
        if digest(p)!=expected[k]:return
    with zipfile.ZipFile(temp,'x',compression=zipfile.ZIP_DEFLATED,compresslevel=4) as out:
        for k,p in items.items():out.write(p,k)
    with zipfile.ZipFile(temp) as z:
        for k,sha in expected.items():
            with z.open(k) as f:
                if hashlib.file_digest(f,'sha256').hexdigest()!=sha:raise ValueError('Archive did not verify')
    if (path/'KEEP').exists():return
    temp.rename(dest)
    for k,p in items.items():
        if (path/'KEEP').exists():break
        if digest(private(path,p))==expected[k]:p.unlink()
    print('Archived and verified prior evidence:',dest,flush=True)
