import json, os, re, sqlite3, subprocess, sys, urllib.parse
LIMIT=200
BUDGET=1572864
CLIP=70000
NAMES=('hermes','hermes-agent')
PREFIX='\x00json:'
ID=re.compile(r'^[A-Za-z0-9_-][A-Za-z0-9._-]{0,511}$')
PROFILE=re.compile(r'^[a-z0-9][a-z0-9_-]{0,63}$')
SUFFIX=re.compile(r'^[A-Za-z0-9._-]{0,64}$')

# hermes.rs omh_tui: the OMH TUI, a Python whose -c program imports omh.tui.app.
def omh_tui(p):
    argv=p.get('argv')
    if not isinstance(argv,list) or not argv or not all(isinstance(a,str) for a in argv): return False
    if not argv[0].rsplit('/',1)[-1].startswith('python'): return False
    return any(argv[i]=='-c' and 'from omh.tui.app import main' in argv[i+1] for i in range(1,len(argv)-1))

# The Hermes home an OMH TUI runs in, from OMH's own live record (omh_bind.py).
OMH_STORE=[None]

def identity():
    pane,process=read_pane(report,True)
    fg=process.get('foreground_processes',[])
    pid=foreground_pid(fg,NAMES)
    if pid is None:
        omh=next((p for p in fg if omh_tui(p)),None)
        pid=omh.get('pid') if omh else None
    got=herdr_identity(pane,pid,'hermes')
    OMH_STORE[0]=pane['agent_session'].get('hermes_home') if got['source']=='omh:live-sessions' else None
    return got,pane.get('agent_status','unknown')

def environment():
    if OMH_STORE[0]: return {'HERMES_HOME':OMH_STORE[0]}
    return {key:os.environ[key] for key in ('HERMES_HOME','HERMES_DATA_DIR_SUFFIX') if key in os.environ}

# hermes_constants.py get_hermes_home(): HERMES_HOME, else ~/.hermes<suffix>
# with the active profile. Only what can be pinned exactly is followed: a
# value naming other variables, or a relative one, is refused, not guessed.
def store(env):
    home=os.path.realpath(os.environ['HOME'])
    value=env.get('HERMES_HOME','')
    if value:
        if '$' in value or '%' in value: raise Refused('unconfined')
        if value=='~' or value.startswith('~/'): value=home+value[1:]
        if not value.startswith('/'): raise Refused('unconfined')
        root=os.path.realpath(value)
    else:
        suffix=env.get('HERMES_DATA_DIR_SUFFIX','')
        if not SUFFIX.match(suffix): raise Refused('unconfined')
        root=os.path.realpath(os.path.join(home,'.hermes'+suffix))
        try: profile=open(os.path.join(root,'active_profile')).read(128).strip()
        except OSError: profile=''
        if profile and profile!='default':
            if not PROFILE.match(profile) or os.path.exists(os.path.join(root,'profiles','.deleted',profile)): raise Refused('unconfined')
            root=os.path.realpath(os.path.join(root,'profiles',profile))
    if not inside(home,root): raise Refused('unconfined')
    db=os.path.realpath(os.path.join(root,'state.db'))
    if not inside(root,db): raise Refused('unconfined')
    return db

def connect(db):
    try:
        with open(db,'rb') as f: header=f.read(100)
    except OSError: raise Refused('missing')
    if len(header)<100 or not header.startswith(b'SQLite format 3\x00'): raise Refused('missing')
    uri='file:'+urllib.parse.quote(db,safe='/')+'?mode=ro'
    # A WAL store with neither sidecar has no live writer, so nothing can be
    # missed by reading it immutable, and SQLite then creates no -shm either.
    if header[18]==2 and not os.path.exists(db+'-wal') and not os.path.exists(db+'-shm'): uri+='&immutable=1'
    conn=sqlite3.connect(uri,uri=True,timeout=5)
    conn.row_factory=sqlite3.Row
    conn.execute('PRAGMA query_only=ON')
    conn.execute('BEGIN')
    return conn

def session(conn,sid):
    return conn.execute('SELECT id,source,model_config,parent_session_id,end_reason FROM sessions WHERE id=?',(sid,)).fetchone()

# hermes_state_messages.py:1909 _is_explicit_fork_child_row.
def fork_child(row,include_reset):
    if row['source']=='tool': return True
    cfg=row['model_config']
    if isinstance(cfg,str):
        try: cfg=json.loads(cfg)
        except ValueError: return False
    if not isinstance(cfg,dict): return False
    markers=[cfg.get('_branched_from'),cfg.get('_delegate_from')]
    if include_reset: markers.append(cfg.get('_reset_from'))
    parent=row['parent_session_id']
    return parent in markers if parent else any(m is not None for m in markers)

# hermes_state_messages.py:1698 _resume_lineage_ids: root-first compression
# ancestors of the session, gated per hop by hermes_state_compression.py:908
# _is_compression_child_row; a fork or reset child is its session alone.
def lineage(conn,sid):
    current=session(conn,sid)
    chain=[sid]
    if fork_child(current,False): return chain,current
    seen={sid}
    while len(chain)<100:
        parent_id=current['parent_session_id']
        if not parent_id or fork_child(current,True): break
        parent=session(conn,parent_id)
        if not parent or parent['end_reason']!='compression' or parent['id'] in seen: break
        seen.add(parent['id']); chain.append(parent['id']); current=parent
    chain.reverse()
    return chain,current

def decode(content):
    # hermes_state_messages.py:164 _decode_content: fail closed to the raw string.
    if isinstance(content,str) and content.startswith(PREFIX):
        try: return json.loads(content[len(PREFIX):])
        except ValueError: return content
    return content

def clip(text): return text if len(text)<=CLIP else text[:CLIP]

# tui_gateway/session_history.py _history_dict_text: text parts read, images
# named, anything else shown by its type.
def parts(value):
    if value is None: return []
    if isinstance(value,str): return [{'t':'text','text':clip(value)}]
    if isinstance(value,dict): value=[value]
    if not isinstance(value,list): return [{'t':'text','text':clip(json.dumps(value))}]
    out=[]
    for part in value:
        if isinstance(part,str): out.append({'t':'text','text':clip(part)}); continue
        if not isinstance(part,dict): out.append({'t':'text','text':'[structured content]'}); continue
        kind=part.get('type')
        if kind in ('text','input_text','output_text') or (kind is None and isinstance(part.get('text'),str)):
            text=part.get('text')
            if not isinstance(text,str): text=part.get('content') if isinstance(part.get('content'),str) else ''
            out.append({'t':'text','text':clip(text)})
        elif kind in ('image_url','input_image','image'): out.append({'t':'image'})
        elif kind in ('input_audio','audio'): out.append({'t':'text','text':'[audio]'})
        else: out.append({'t':'text','text':'[%s]'%kind if isinstance(kind,str) and kind else '[structured content]'})
    return out

def calls(raw):
    if raw is None or raw=='': return [],False
    try: value=json.loads(raw)
    except ValueError: return [],True
    if not isinstance(value,list): return [],True
    out=[]
    for call in value:
        fn=call.get('function') if isinstance(call,dict) else None
        if not isinstance(fn,dict): return out,True
        args=fn.get('arguments')
        out.append({'id':str(call.get('id') or ''),'name':str(fn.get('name') or ''),'args':clip(args if isinstance(args,str) else json.dumps(args))})
    return out,False

def project(row):
    found,bad=calls(row['tool_calls'])
    reasoning=row['reasoning_content'] or row['reasoning'] or ''
    return {'id':row['id'],'role':row['role'],'ts':row['timestamp'],'parts':parts(decode(row['content'])),
        'reasoning':clip(reasoning) if isinstance(reasoning,str) else '','tool_calls':found,'tool_calls_unreadable':bad,
        'tool_call_id':row['tool_call_id'],'tool_name':row['tool_name'],'finish':row['finish_reason'],
        'summary':row['_compressed_summary']==1}

def main():
    got,status=identity()
    if got!=expect or got['agent']!='hermes' or got['kind']!='id' or not got['pid']: return {'changed':True}
    sid=got['path']
    if not ID.match(sid): return {'changed':True}
    db=store(environment())
    # Hermes is a live writer in WAL mode: the watcher follows the -wal too.
    if opts.get('watch'): return watching(db)
    conn=connect(db)
    try: versions=[row[0] for row in conn.execute('SELECT version FROM schema_version').fetchall()]
    except sqlite3.DatabaseError: versions=[]
    if versions!=[opts['schema']]: return {'version':versions[0] if len(versions)==1 and isinstance(versions[0],int) else None}
    # gateway-local-sessions: a logical id's receipt names its physical row;
    # this is a lookup of that exact id, never a choice among sessions.
    receipt=conn.execute('SELECT value FROM state_meta WHERE key=?',('gateway.local_policy.v1:'+sid,)).fetchone()
    if receipt is not None:
        try: target=json.loads(receipt[0])['entry']['session_id']
        except (ValueError,KeyError,TypeError): target=None
        if isinstance(target,str) and ID.match(target): sid=target
    if session(conn,sid) is None: return {'error':'missing'}
    chain,root=lineage(conn,sid)
    marks=','.join('?'*len(chain))
    # hermes_state_messages.py:1730 the display set, minus what Hermes never
    # shows (session-storage docs: session_meta, hidden, model-only, [System:
    # switches) and, statelessly so no page repeats one, a compaction clone:
    # a row whose message_uid an earlier visible row of the lineage holds.
    visible=('m.session_id IN (%s) AND (m.active=1 OR m.compacted=1) AND m.role!=\'session_meta\''
        ' AND COALESCE(m.display_kind,\'\')!=\'hidden\''
        ' AND COALESCE(json_extract(CASE WHEN json_valid(m.display_metadata) THEN m.display_metadata ELSE \'{}\' END,\'$._model_only\'),0) NOT IN (1,\'1\')'
        ' AND NOT (m.role=\'user\' AND substr(COALESCE(m.content,\'\'),1,8)=\'[System:\')'
        ' AND NOT (m.message_uid IS NOT NULL AND EXISTS (SELECT 1 FROM messages e WHERE e.session_id IN (%s)'
        ' AND e.message_uid=m.message_uid AND e.id<m.id AND (e.active=1 OR e.compacted=1)))')%(marks,marks)
    bound=tuple(chain)*2
    select='SELECT m.* FROM messages m WHERE '+visible
    size=conn.execute('SELECT COALESCE(MAX(id),0)+1 FROM messages WHERE session_id IN (%s)'%marks,tuple(chain)).fetchone()[0]
    mode=opts['mode']; cursor=int(opts.get('cursor',0))
    reset=mode=='tail' or (mode=='after' and cursor>size)
    if reset: found=conn.execute(select+' ORDER BY m.id DESC LIMIT ?',bound+(LIMIT,)).fetchall()[::-1]
    elif mode=='before': found=conn.execute(select+' AND m.id<? ORDER BY m.id DESC LIMIT ?',bound+(cursor,LIMIT)).fetchall()[::-1]
    # Hermes inserts a row whole, so the next page starts at the cursor itself.
    else: found=conn.execute(select+' AND m.id>=? ORDER BY m.id LIMIT ?',bound+(cursor,LIMIT)).fetchall()
    rows=[]; used=0
    newest_first=mode=='before' or reset
    for row in (found[::-1] if newest_first else found):
        packed=json.dumps(project(row),separators=(',',':'))
        if used+len(packed.encode())>BUDGET:
            if not rows: raise OverflowError()
            break
        used+=len(packed.encode()); rows.append(json.loads(packed))
    if newest_first: rows.reverse()
    start=rows[0]['id'] if rows else (size if reset else cursor)
    end=rows[-1]['id']+1 if rows else (size if reset else cursor)
    older=conn.execute('SELECT 1 FROM messages m WHERE '+visible+' AND m.id<? LIMIT 1',bound+(start,)).fetchone() is not None
    conn.close()
    after,_=identity()
    if after!=expect: return {'changed':True}
    return {'status':status,'reset':reset,'size':size,'start':start,'end':end,'has_older':older,
        'boundary':(mode!='after' or reset) and root['parent_session_id'] is not None,'rows':rows}
try:
    print(json.dumps(main(),separators=(',',':')))
except Refused as refusal:
    print(json.dumps({'error':str(refusal)}))
except OverflowError:
    print('{"too_large":true}')
except Exception:
    sys.exit(1)
