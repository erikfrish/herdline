import hashlib, json, os, re, stat, subprocess, sys
MAX_FILE=33554432
MAX_HEAD=1048576
MAX_SIDECAR=256
MAX_MARKER=4096
MAX_DIRS=4096
UUID=re.compile(r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}')
MAX_CHILDREN=8
CHILD_HEAD=16384
CHILD_TAIL=65536
PID=re.compile(r'[1-9][0-9]{0,9}')
GEN=re.compile(r'[0-9a-f]{32}')
PANE=re.compile(r'[A-Za-z0-9:_-]{1,64}')
BASE=re.compile(r'/[A-Za-z0-9._/-]*')
NODE=re.compile(r'node(js)?[0-9.]*')

class Refuse(Exception): pass
class Changed(Exception): pass
class Fail(Exception): pass

def reply(head, data=b''):
    sys.stdout.buffer.write(json.dumps(head).encode()+b'\n'+data)

def launcher(argv):
    if not isinstance(argv,list) or len(argv)<2 or not all(isinstance(a,str) for a in argv[:2]): return False
    return bool(NODE.fullmatch(argv[0].rsplit('/',1)[-1])) and argv[1].startswith('/') and argv[1].rsplit('/',1)[-1]=='gemini'

def identity():
    pane,process=read_pane(report,False)
    procs=process.get('foreground_processes') or []
    if pane.get('agent')!='gemini': raise Changed()
    tokens=pane.get('tokens') or {}
    sid,pid,gen=(tokens.get(k) for k in ('hl_gemini_id','hl_gemini_pid','hl_gemini_gen'))
    if not all(isinstance(v,str) for v in (sid,pid,gen)) or not (UUID.fullmatch(sid) and PID.fullmatch(pid) and GEN.fullmatch(gen)): raise Refuse('gemini_session_unbound')
    pid=int(pid)
    owned=[p for p in procs if isinstance(p,dict) and p.get('pid')==pid]
    if len(owned)!=1 or not launcher(owned[0].get('argv')): raise Refuse('gemini_binding_stale')
    got={'pane_id':pane['pane_id'],'terminal_id':pane['terminal_id'],'pid':pid,'path':sid,'agent':'gemini','source':'user:gemini-session','kind':'id'}
    return got,gen,pane.get('agent_status','unknown'),pane.get('sidecar') or pane['pane_id']

def private(path):
    try: st=os.lstat(path)
    except FileNotFoundError: raise Refuse('gemini_binding_stale')
    if not stat.S_ISDIR(st.st_mode) or st.st_uid!=os.getuid() or st.st_mode&0o077: raise Refuse('gemini_sidecar_unsafe')

def owned_text(path):
    try: fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
    except FileNotFoundError: raise Refuse('gemini_binding_stale')
    except OSError: raise Refuse('gemini_sidecar_unsafe')
    with os.fdopen(fd,'rb') as handle:
        st=os.fstat(fd)
        if not stat.S_ISREG(st.st_mode) or st.st_uid!=os.getuid() or st.st_mode&0o077 or st.st_nlink!=1 or st.st_size>MAX_SIDECAR: raise Refuse('gemini_sidecar_unsafe')
        return handle.read(MAX_SIDECAR+1)

def sidecar(pane, pid, gen, sid):
    # sidecar.js's rule: a plain absolute runtime dir that is its own
    # realpath, and it and herdline-gemini private dirs of this uid.
    if not isinstance(pane,str) or not PANE.fullmatch(pane): raise Refuse('gemini_sidecar_unsafe')
    base=os.environ.get('XDG_RUNTIME_DIR') or '/run/user/%d'%os.getuid()
    if not BASE.fullmatch(base) or os.path.realpath(base)!=base: raise Refuse('gemini_sidecar_unsafe')
    private(base)
    folder=os.path.join(base,'herdline-gemini')
    private(folder)
    raw=owned_text(os.path.join(folder,pane+'.json'))
    try: value=json.loads(raw)
    except ValueError: raise Refuse('gemini_sidecar_unsafe')
    if not isinstance(value,dict) or set(value)!={'pid','nonce'} or type(value['pid']) is not int or not isinstance(value['nonce'],str): raise Refuse('gemini_sidecar_unsafe')
    if value['pid']!=pid or value['nonce']!=gen: raise Refuse('gemini_binding_stale')
    # The session this launch's hook last published: tokens Herdr kept from
    # before a SessionStart it did not take name another one.
    if owned_text(os.path.join(folder,pane+'.'+gen+'.session'))!=sid.encode(): raise Refuse('gemini_binding_stale')

def bind():
    got,gen,status,key=identity()
    if got!=expect: raise Changed()
    sidecar(key,got['pid'],gen,got['path'])
    return gen,status

def regular(path, limit):
    try: fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
    except FileNotFoundError: return None
    except OSError: raise Fail('unconfined')
    handle=os.fdopen(fd,'rb')
    st=os.fstat(fd)
    if not stat.S_ISREG(st.st_mode): handle.close(); raise Fail('unconfined')
    if st.st_size>limit: handle.close(); raise Refuse('gemini_session_too_large')
    return handle,st

def directory(path):
    try: st=os.lstat(path)
    except FileNotFoundError: return False
    if stat.S_ISLNK(st.st_mode): raise Fail('unconfined')
    return stat.S_ISDIR(st.st_mode)

def root():
    home=os.path.realpath(os.environ['HOME'])
    value=os.environ.get('GEMINI_CLI_HOME')
    base=home
    if value:
        if not value.startswith('/') or any(ord(c)<32 for c in value): raise Fail('unconfined')
        base=os.path.realpath(value)
        if os.path.commonpath([home,base])!=home: raise Fail('outside_home')
    tmp=os.path.join(base,'.gemini','tmp')
    if os.path.realpath(tmp)!=tmp: raise Fail('unconfined')
    return tmp

def header(handle):
    line=handle.read(MAX_HEAD).split(b'\n',1)[0]
    handle.seek(0)
    try: value=json.loads(line.decode('utf-8'))
    except ValueError: return None
    return value if isinstance(value,dict) else None

def find(tmp, sid):
    name=re.compile(r'session-[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}-[0-9]{2}(-[0-9]+)?-'+sid[:8]+r'\.jsonl')
    if not directory(tmp): return []
    slugs=os.listdir(tmp)
    if len(slugs)>MAX_DIRS: raise Fail('unconfined')
    found=[]
    for slug in sorted(slugs):
        if slug.startswith('.') or not directory(os.path.join(tmp,slug)): continue
        chats=os.path.join(tmp,slug,'chats')
        if not directory(chats): continue
        names=os.listdir(chats)
        if len(names)>MAX_DIRS*16: raise Fail('unconfined')
        for entry in sorted(names):
            if not name.fullmatch(entry): continue
            opened=regular(os.path.join(chats,entry),MAX_FILE)
            if opened is None: continue
            handle,st=opened
            head=header(handle)
            if head is not None and head.get('sessionId')==sid: found.append((slug,os.path.join(chats,entry),handle,st,head))
            else: handle.close()
    return found

def owner(tmp, slug, head):
    # ProjectRegistry: the slug dir's .project_root names the project whose
    # sha256 is the projectHash; a legacy dir is named by the hash itself.
    project=head.get('projectHash')
    if not isinstance(project,str): return False
    opened=regular(os.path.join(tmp,slug,'.project_root'),MAX_MARKER)
    if opened is None: return slug==project
    handle,_=opened
    with handle: marker=handle.read(MAX_MARKER).decode('utf-8','replace').strip()
    return hashlib.sha256(marker.encode()).hexdigest()==project

def children(chats, sid):
    # A running invoke_agent child's own record: chats/<sid>/<uuid>.jsonl,
    # each opened in that dir's fd. A link, at the dir or a file, is never
    # followed; nothing unusual there refuses the session itself.
    try: fd=os.open(os.path.join(chats,sid),os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW|os.O_NONBLOCK)
    except OSError: return None,[]
    names=os.listdir(fd)
    if len(names)>MAX_DIRS: return fd,[]
    found=[]
    for entry in sorted(names):
        if not (entry.endswith('.jsonl') and UUID.fullmatch(entry[:-6])): continue
        try: st=os.lstat(entry,dir_fd=fd)
        except FileNotFoundError: continue
        if stat.S_ISREG(st.st_mode): found.append((entry[:-6],st))
    return fd,found

def child_bytes(folder, kid):
    # Its first and last lines whole: the header and query, and what it does now.
    try: fd=os.open(kid+'.jsonl',os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=folder)
    except OSError: return b''
    try:
        st=os.fstat(fd)
        if not stat.S_ISREG(st.st_mode): return b''
        if st.st_size<=CHILD_HEAD+CHILD_TAIL: return os.pread(fd,CHILD_HEAD+CHILD_TAIL,0)
        head=os.pread(fd,CHILD_HEAD,0)
        tail=os.pread(fd,CHILD_TAIL,st.st_size-CHILD_TAIL)
        return head[:head.rfind(b'\n')+1]+tail[tail.find(b'\n')+1:]
    finally: os.close(fd)

def main():
    gen,status=bind()
    sid=expect['path']
    tmp=root()
    found=find(tmp,sid)
    folder=None
    try:
        if not found: return reply({'error':'missing'})
        if len(found)>1: raise Refuse('gemini_session_ambiguous')
        slug,path,handle,st,head=found[0]
        if not owner(tmp,slug,head): raise Refuse('gemini_session_foreign')
        if opts.get('watch'): return reply(watching(path))
        folder,kids=children(os.path.dirname(path),sid)
        seen=''.join('%s:%d:%d:%d;'%(kid,s.st_ino,s.st_size,s.st_mtime_ns) for kid,s in kids)
        stamp=int(hashlib.sha256(('%d:%d:%d:%d:%s:%s'%(st.st_dev,st.st_ino,st.st_size,st.st_mtime_ns,path,seen)).encode()).hexdigest()[:13],16) or 1
        out={'stamp':stamp,'size':st.st_size,'status':status}
        fresh=opts.get('stamp')!=stamp
        data=handle.read(st.st_size) if fresh else b''
        parts=[]
        if fresh:
            # A child the session names as an agentId has ended there.
            left=[kid for kid in kids if not re.search(rb'"agentId"\s*:\s*"'+kid[0].encode()+rb'"',data)]
            left.sort(key=lambda kid:kid[1].st_mtime_ns,reverse=True)
            parts=[(kid,child_bytes(folder,kid)) for kid,_ in left[:MAX_CHILDREN]]
            out['children']=[kid for kid,_ in parts]
            out['parts']=[len(data)]+[len(b) for _,b in parts]
    finally:
        for entry in found: entry[2].close()
        if folder is not None: os.close(folder)
    after,_=bind()
    if after!=gen: raise Changed()
    if not fresh: out['not_modified']=True
    reply(out,data+b''.join(b for _,b in parts))

try: main()
except Changed: reply({'changed':True})
except Refuse as refusal: reply({'refused':refusal.args[0]})
except Fail as failure: reply({'error':failure.args[0]})
except Exception:
    sys.exit(1)
