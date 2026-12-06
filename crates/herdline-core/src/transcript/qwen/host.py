import hashlib, json, os, re, stat, subprocess, sys
MAX_FILE=33554432
SESSION_ID=re.compile(r'[0-9a-fA-F-]{32,36}')

def reply(head, data=b''):
    sys.stdout.buffer.write(json.dumps(head).encode()+b'\n'+data)

def identity():
    pane,process=read_pane(report,False)
    pid=foreground_pid(process.get('foreground_processes',[]),('qwen',),('@qwen-code','qwen-code','cli.js'))
    got=herdr_identity(pane,pid,'qwen')
    return got,pane.get('agent_status','unknown'),pane.get('foreground_cwd') or pane.get('cwd')

class OutsideHome(Exception): pass

def base_dir(home):
    value=os.environ.get('QWEN_RUNTIME_DIR') or os.environ.get('QWEN_HOME')
    if not value: return os.path.join(home,'.qwen')
    if value=='~': value=home
    elif value.startswith('~/'): value=os.path.join(home,value[2:])
    if not value.startswith('/') or any(ord(c)<32 for c in value): return None
    base=os.path.realpath(value)
    if base==home or os.path.commonpath([home,base])!=home: raise OutsideHome()
    return base

def main():
    got,status,cwd=identity()
    if got!=expect or got['agent']!='qwen' or got['kind']!='id' or not got['pid']: return reply({'changed':True})
    sid=got['path']
    if not SESSION_ID.fullmatch(sid): return reply({'error':'bad_id'})
    if not isinstance(cwd,str) or not cwd.startswith('/'): return reply({'error':'no_cwd'})
    home=os.path.realpath(os.environ['HOME'])
    try: base=base_dir(home)
    except OutsideHome: return reply({'error':'outside_home'})
    except (OSError,UnicodeDecodeError): base=None
    if base is None: return reply({'error':'unconfined'})
    chats=os.path.join(base,'projects',re.sub(r'[^a-zA-Z0-9]','-',cwd),'chats')
    for path in (os.path.join(chats,sid+'.jsonl'),os.path.join(chats,'archive',sid+'.jsonl')):
        try: fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
        except FileNotFoundError: continue
        except OSError: return reply({'error':'unconfined'})
        break
    else: return reply({'error':'missing'})
    if opts.get('watch'):
        os.close(fd)
        return reply(watching(path))
    with os.fdopen(fd,'rb') as handle:
        st=os.fstat(fd)
        if not stat.S_ISREG(st.st_mode) or st.st_ino==0: return reply({'error':'unconfined'})
        # No link anywhere below the base: the open file is that very path.
        if os.path.realpath('/proc/self/fd/%d'%fd)!=path: return reply({'error':'unconfined'})
        if st.st_size>MAX_FILE: return reply({'error':'too_large'})
        stamp=int(hashlib.sha256(('%d:%d:%d:%d:%s'%(st.st_dev,st.st_ino,st.st_size,st.st_mtime_ns,path)).encode()).hexdigest()[:13],16) or 1
        head={'stamp':stamp,'size':st.st_size,'status':status}
        if opts.get('stamp')==stamp: return reply(dict(head,not_modified=True))
        data=handle.read(st.st_size)
    if not data: return reply(head)
    try: first=json.JSONDecoder().raw_decode(data.split(b'\n',1)[0].decode('utf-8'))[0]
    except ValueError: return reply({'error':'foreign'})
    if not isinstance(first,dict): return reply({'error':'foreign'})
    subtype=str(first.get('subtype') or '')
    if subtype.startswith('managed_session_') or (subtype=='session_execution_engine' and (first.get('systemPayload') or {}).get('engine')=='managed'): return reply({'managed':True})
    # getProjectHash: sha256 of the record's cwd against the pane's.
    owner=hashlib.sha256(str(first.get('cwd')).encode()).digest()==hashlib.sha256(cwd.encode()).digest()
    if str(first.get('sessionId','')).lower()!=sid.lower() or not owner: return reply({'error':'foreign'})
    reply(head,data)

try: main()
except Exception:
    sys.exit(1)
