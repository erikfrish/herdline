import hashlib, json, os, re, stat, subprocess, sys
MAX_FILE=33554432
SID=re.compile(r'session_[A-Za-z0-9._-]{1,500}')

# Herdr's name is the process's comm (platform/linux.rs:385-387). Kimi Code
# sets process.title to kimi-code first thing (cli/main.ts:181,
# constant/app.ts:7), so comm reads kimi-code once main() runs; Herdr knows
# it as kimi or kimi-code (detect/mod.rs:213), or as node running the npm
# package's entry (:723-731). Anything else is refused.
NAMES=('kimi','kimi-code')
ENTRY=(b'node_modules',b'@moonshot-ai',b'kimi-code',b'dist',b'main.mjs')

# kimi.rs foreground_pid: the first argument after argv[0] that is no option,
# its last five path parts, ASCII case folded as Herdr compares them.
def node_kimi(argv):
    if not isinstance(argv,list): return False
    script=next((a for a in argv[1:] if isinstance(a,str) and not a.startswith('-')),None)
    if script is None: return False
    parts=[part.encode('utf-8','surrogatepass').lower() for part in re.split(r'[/\\]',script) if part]
    return tuple(parts[-len(ENTRY):])==ENTRY

def identity():
    pane,process=read_pane(report,True)
    fg=process.get('foreground_processes',[])
    pid=next((p.get('pid') for p in fg if p.get('name') in NAMES),None) or next((p.get('pid') for p in fg if p.get('name') in NODE_NAMES and node_kimi(p.get('argv'))),None)
    got=herdr_identity(pane,pid,'kimi')
    return got,pane.get('agent_status','unknown'),pane.get('foreground_cwd')

def inside(root,path): return path!=root and os.path.commonpath([root,path])==root

def environment():
    return {key:os.environ[key] for key in ('HOME','KIMI_CODE_HOME') if key in os.environ}

# paths.ts:38-43: KIMI_CODE_HOME verbatim when non-empty, no ~ expansion,
# else this user's home's .kimi-code. A relative value would resolve against
# Kimi's cwd, which this does not guess: refused, never the default store.
def store(env):
    home=os.path.realpath(os.environ['HOME'])
    root=env.get('KIMI_CODE_HOME','')
    if root:
        if not root.startswith('/'): raise Refused('kimi_store_outside_home')
    else:
        root=os.path.join(env['HOME'],'.kimi-code')
    root=os.path.realpath(root)
    if not inside(home,root): raise Refused('kimi_store_outside_home')
    return root

# session-store.ts:340-367 findSessionDir: index entries for the id that
# resolve under sessions/ with the id as their name, and the bucket scan
# sessions/*/<id>. Kimi takes the first hit; here every hit is resolved and
# more than one distinct directory is refused. A tombstone has no
# sessionDir. Realpath, where Kimi resolves lexically.
def find(root,sid):
    sessions=os.path.realpath(os.path.join(root,'sessions'))
    if not inside(root,sessions): raise Refused('kimi_store_outside_home')
    found=set()
    try:
        with open(os.path.join(root,'session_index.jsonl'),'rb') as handle: index=handle.read(MAX_FILE)
    except FileNotFoundError: index=b''
    except OSError: raise Refused('kimi_store_unreadable')
    for line in index.splitlines():
        try: entry=json.loads(line)
        except ValueError: continue
        if not isinstance(entry,dict) or entry.get('sessionId')!=sid: continue
        path=entry.get('sessionDir')
        if not isinstance(path,str) or not path.startswith('/'): continue
        real=os.path.realpath(path)
        if inside(sessions,real) and os.path.basename(real)==sid and os.path.isdir(real): found.add(real)
    try: buckets=list(os.scandir(sessions))
    except FileNotFoundError: buckets=[]
    except OSError: raise Refused('kimi_store_unreadable')
    for bucket in buckets:
        if not bucket.is_dir(follow_symlinks=False): continue
        path=os.path.join(sessions,bucket.name,sid)
        if not os.path.isdir(path): continue
        real=os.path.realpath(path)
        if not inside(sessions,real): raise Refused('kimi_store_outside_home')
        found.add(real)
    if not found: raise LookupError()
    if len(found)>1: raise Refused('kimi_session_ambiguous')
    return found.pop()

def regular(path,limit):
    try: st=os.lstat(path)
    except FileNotFoundError: raise LookupError()
    except OSError: raise Refused('kimi_store_unreadable')
    if not stat.S_ISREG(st.st_mode): raise Refused('kimi_store_unreadable')
    try: fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
    except OSError: raise Refused('kimi_store_unreadable')
    opened=os.fstat(fd)
    if (opened.st_dev,opened.st_ino)!=(st.st_dev,st.st_ino) or not stat.S_ISREG(opened.st_mode) or os.path.realpath('/proc/self/fd/%d'%fd)!=path:
        os.close(fd); raise Refused('kimi_store_unreadable')
    if opened.st_size>limit:
        os.close(fd); raise Refused('kimi_session_too_large' if limit==MAX_FILE else 'kimi_store_unreadable')
    return fd,opened

def read_all(fd,size):
    chunks=[]; left=size
    while left>0:
        chunk=os.read(fd,min(left,1048576))
        if not chunk: break
        chunks.append(chunk); left-=len(chunk)
    return b''.join(chunks)

# session-store.ts:324-338 readState (state.json, then the legacy
# session-meta/state.json) and sessionMetadataService.ts:317-320: cwd ??
# workDir, so only a missing or null cwd falls back.
def bound_cwd(sdir):
    for path in (os.path.join(sdir,'state.json'),os.path.join(sdir,'session-meta','state.json')):
        try: fd,st=regular(path,1048576)
        except LookupError: continue
        try: raw=read_all(fd,st.st_size)
        finally: os.close(fd)
        try: state=json.loads(raw)
        except ValueError: continue
        if not isinstance(state,dict): continue
        value=state['cwd'] if state.get('cwd') is not None else state.get('workDir')
        if isinstance(value,str) and value: return value
        break
    raise Refused('kimi_store_unreadable')

def main():
    got,status,running=identity()
    if got!=expect or got['agent']!='kimi' or got['kind']!='id': return {'changed':True},b''
    sid=got['path']
    if not isinstance(sid,str) or not SID.fullmatch(sid): return {'changed':True},b''
    if not got['pid']: raise Refused('kimi_process_unnamed')
    root=store(environment())
    try: sdir=find(root,sid)
    except LookupError: return {'error':'missing'},b''
    cwd=bound_cwd(sdir)
    # The session must be the one the running process works in: its state
    # cwd against Herdr's foreground_cwd (the OS working directory of the
    # pane's foreground process), never where the pane started.
    if not isinstance(running,str) or not running.startswith('/'): return {'error':'foreign'},b''
    running=os.path.realpath(running)
    if not cwd.startswith('/') or os.path.realpath(cwd)!=running: return {'error':'foreign'},b''
    path=os.path.join(sdir,'agents','main','wire.jsonl')
    if opts.get('watch'): return watching(path),b''
    try: fd,st=regular(path,MAX_FILE)
    except LookupError: return {'error':'missing'},b''
    try:
        stamp=int(hashlib.sha256(('%d:%d:%d:%d:%s'%(st.st_dev,st.st_ino,st.st_size,st.st_mtime_ns,path)).encode()).hexdigest()[:13],16) or 1
        head={'stamp':stamp,'size':st.st_size,'status':status}
        if opts.get('stamp')==stamp:
            head['not_modified']=True; data=b''
        else: data=read_all(fd,st.st_size)
    finally: os.close(fd)
    after=identity()[0]
    if after!=expect: return {'changed':True},b''
    return head,data

try:
    head,data=main()
    sys.stdout.buffer.write(json.dumps(head).encode()+b'\n'+data)
except Refused as refusal:
    sys.stdout.buffer.write(json.dumps({'format':str(refusal)}).encode()+b'\n')
except Exception:
    sys.exit(1)
