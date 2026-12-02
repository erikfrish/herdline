import json, os, re, sqlite3, stat, subprocess, sys, urllib.parse, zlib
LIMIT=200
BUDGET=1572864
# Rust's per-item caps (transcript.rs TEXT_LIMIT, RESULT_LIMIT, ARGS_LIMIT) in
# UTF-8 bytes, plus a few so Rust still sees the field as cut and says so.
TEXT=65536+4; RESULT=16384+4; ARGS=8192+4
# Kilo lists a session's messages by (time_created, id) (opencode/src/
# session/message-v2.ts:585; index message_session_time_created_id_idx,
# core/src/session/sql.ts:86; time_created NOT NULL, core/src/database/
# schema.sql.ts:4-5). An offset is a message's place in that order times KEY
# plus 20 bits of its id's CRC, so a later page can tell that the place it
# last showed now holds another message (a revert, an import or a late older
# message shifted the order) and starts over from the tail.
KEY=1<<20
NAMES=('kilo','kilo-code')
ID=re.compile(r'^ses_[A-Za-z0-9]{1,64}$')
# The v1 columns this reads (packages/core/src/session/sql.ts:24-114).
NEED={'session':{'id'},'message':{'id','session_id','time_created','data'},'part':{'id','message_id','session_id','data'}}

def check(mid): return zlib.crc32(str(mid).encode())&(KEY-1)

def identity():
    pane,process=read_pane(report,True)
    fg=process.get('foreground_processes',[])
    pid=next((p.get('pid') for name in NAMES for p in fg if p.get('name')==name),None)
    got=herdr_identity(pane,pid,'kilo')
    return got,pane.get('agent_status','unknown')

def environment():
    return {key:os.environ[key] for key in ('HOME','XDG_DATA_HOME','KILO_DB') if key in os.environ}

# core/src/global.ts:21-22 data = xdgData/kilo, CR/LF stripped; xdg-basedir
# takes XDG_DATA_HOME, else HOME/.local/share. database.ts:50-60 KILO_DB:
# ':memory:' or absolute as is, else under data; otherwise data/kilo.db. A
# channel db (kilo-<channel>.db) or a legacy opencode-<channel>.db is never
# tried. What cannot be placed inside this user's home is refused before
# anything there is opened.
def store(env):
    home=os.path.realpath(os.environ['HOME'])
    clean=lambda value: re.sub(r'[\r\n]+','',value)
    xdg=clean(env.get('XDG_DATA_HOME','')) or os.path.join(clean(env['HOME']),'.local','share')
    if not xdg.startswith('/'): raise Refused('kilo_store_outside_home')
    data=os.path.join(xdg,'kilo')
    value=env.get('KILO_DB','')
    if value==':memory:': raise Refused('kilo_store_in_memory')
    db=value if value.startswith('/') else os.path.join(data,value or 'kilo.db')
    db=os.path.realpath(db)
    if not inside(home,db): raise Refused('kilo_store_outside_home')
    return db

# mode=ro, never immutable: Kilo is a live writer, and an immutable read can
# see stale or torn pages. A store SQLite cannot open read-only is refused,
# with no fallback. Only a regular file is opened, by the one resolved path:
# a FIFO or device there would block or misread, and a symlinked -wal or -shm
# sidecar would let SQLite read outside the checked path. On a WAL store
# with no -wal or -shm and a writable dir, a read-only open creates both,
# owned by this user and left after close: -wal empty, -shm only SQLite's
# wal-index. It never writes the db (query_only, and a read-only close
# skips the checkpoint).
def connect(db):
    try: st=os.stat(db)
    except FileNotFoundError: raise LookupError()
    except OSError: raise Refused('kilo_store_unreadable')
    if not stat.S_ISREG(st.st_mode): raise Refused('kilo_store_unreadable')
    if any(os.path.islink(db+side) for side in ('-wal','-shm')): raise Refused('kilo_store_unreadable')
    try:
        fd=os.open(db,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
        try:
            opened=os.fstat(fd)
            header=os.read(fd,100)
        finally: os.close(fd)
    except OSError: raise Refused('kilo_store_unreadable')
    if (opened.st_dev,opened.st_ino)!=(st.st_dev,st.st_ino) or not stat.S_ISREG(opened.st_mode): raise Refused('kilo_store_unreadable')
    if len(header)<100 or not header.startswith(b'SQLite format 3\x00'): raise LookupError()
    try:
        conn=sqlite3.connect('file:'+urllib.parse.quote(db,safe='/')+'?mode=ro',uri=True,timeout=5)
        conn.row_factory=sqlite3.Row
        conn.execute('PRAGMA query_only=ON')
        conn.execute('BEGIN')
        conn.execute('SELECT count(*) FROM sqlite_master').fetchone()
    except sqlite3.DatabaseError: raise Refused('kilo_store_unreadable')
    return conn

def columns(conn,table): return {row[1] for row in conn.execute('PRAGMA table_info(%s)'%table)}

# Cut to `limit` UTF-8 bytes on a character boundary.
def clip(text,limit): return text if len(text)*4<=limit else text.encode()[:limit].decode(errors='ignore')

def text(value): return value if isinstance(value,str) else ''

def load(raw):
    try: value=json.loads(raw)
    except (TypeError,ValueError): return None
    return value if isinstance(value,dict) else None

def image(mime): return isinstance(mime,str) and mime.lower().startswith('image/')

# schema/src/v1/session.ts:102-361 Part: only what Chat shows, never a url.
def part(raw):
    p=load(raw)
    if p is None: return {'t':'unreadable'}
    kind=p.get('type')
    if kind in ('text','reasoning'): return {'t':kind,'text':clip(text(p.get('text')),TEXT),'synthetic':p.get('synthetic') is True}
    if kind=='file': return {'t':'file','image':image(p.get('mime')),'mime':text(p.get('mime'))[:128],'name':text(p.get('filename'))[:256]}
    if kind=='tool':
        state=p.get('state') if isinstance(p.get('state'),dict) else {}
        attachments=state.get('attachments') if isinstance(state.get('attachments'),list) else []
        return {'t':'tool','call':text(p.get('callID'))[:256],'name':text(p.get('tool'))[:128],'status':text(state.get('status'))[:32],
            'input':clip(dump(state.get('input',{})),ARGS),'output':clip(text(state.get('output')),RESULT),'error':clip(text(state.get('error')),RESULT),
            'images':sum(1 for a in attachments if isinstance(a,dict) and image(a.get('mime')))}
    return {'t':kind if isinstance(kind,str) and kind else 'unknown'}

# schema/src/v1/session.ts:374-535 User/Assistant: role, summary, error,
# finish, usage.
def info(data):
    error=data.get('error') if isinstance(data.get('error'),dict) else {}
    details=error.get('data') if isinstance(error.get('data'),dict) else {}
    out={'role':text(data.get('role')),'summary':data.get('summary') is True,'finish':data.get('finish') if isinstance(data.get('finish'),str) else None}
    if text(error.get('name')): out['error']={'name':error['name'][:128],'message':clip(text(details.get('message')),516)}
    if isinstance(data.get('tokens'),dict): out['tokens']=data['tokens']; out['cost']=data.get('cost')
    return out

def project(conn,sid,place,row):
    data=load(row['data'])
    parts=[part(p[0]) for p in conn.execute('SELECT data FROM part WHERE message_id=? AND session_id=? ORDER BY id',(row['id'],sid))]
    return {'id':place*KEY+check(row['id']),'mid':row['id'],'ts':row['time_created'],'bad':data is None,'info':info(data or {}),'parts':parts}

# One message whose parts alone pass the budget keeps the parts that fit, in
# order, and a mark that the rest is cut, so it never fails the page.
def fit(item):
    parts=item['parts']; item['parts']=[]
    used=len(dump(item).encode())+64
    for p in parts:
        size=len(dump(p).encode())+1
        if used+size>BUDGET: break
        item['parts'].append(p); used+=size
    item['parts'].append({'t':'cut'})
    return item

def main():
    got,status=identity()
    if got!=expect or got['agent']!='kilo' or got['kind']!='id' or not got['pid']: return {'changed':True}
    sid=got['path']
    if not ID.match(sid): return {'changed':True}
    db=store(environment())
    try: conn=connect(db)
    except LookupError: return {'error':'missing'}
    if any(not need<=columns(conn,table) for table,need in NEED.items()): raise Refused('kilo_store_layout')
    if conn.execute('SELECT 1 FROM session WHERE id=?',(sid,)).fetchone() is None: return {'error':'missing'}
    select='SELECT id,time_created,data FROM message WHERE session_id=? ORDER BY time_created,id LIMIT ? OFFSET ?'
    n=conn.execute('SELECT count(*) FROM message WHERE session_id=?',(sid,)).fetchone()[0]
    if n==0 and {'session_id','seq'}<=columns(conn,'session_message'):
        # kilocode_change sql.ts:144: v2 rows carry seq only when the
        # experimental event system wrote them; those are not decoded here.
        if conn.execute('SELECT 1 FROM session_message WHERE session_id=? AND seq IS NOT NULL LIMIT 1',(sid,)).fetchone(): raise Refused('kilo_event_store')
    size=n*KEY
    at=lambda place: conn.execute(select,(sid,1,place)).fetchone()
    mode=opts['mode']; cursor=int(opts.get('cursor',0))
    reset=mode=='tail'
    if mode=='after':
        # The message last shown must still be at its place. Kilo upserts a
        # message and its parts as it streams, so this page rereads it.
        last,mark=divmod(max(cursor-1,0),KEY)
        shown=at(last) if cursor<=size else None
        reset=shown is None or check(shown['id'])!=mark
        first=last
    elif mode=='before':
        end,mark=divmod(cursor,KEY)
        reset=cursor>size or (end<n and check(at(end)['id'])!=mark)
        first=max(0,end-LIMIT)
    if reset: first=max(0,n-LIMIT); end=n
    elif mode=='after': end=min(n,first+LIMIT)
    found=list(enumerate(conn.execute(select,(sid,end-first,first)).fetchall(),first))
    rows=[]; used=0
    newest_first=mode=='before' or reset
    for place,row in (found[::-1] if newest_first else found):
        item=project(conn,sid,place,row)
        packed=dump(item).encode()
        if used+len(packed)>BUDGET:
            if rows: break
            item=fit(item); packed=dump(item).encode()
        used+=len(packed); rows.append(item)
    if newest_first: rows.reverse()
    start=rows[0]['id'] if rows else (size if reset else cursor)
    end=rows[-1]['id']+1 if rows else (size if reset else cursor)
    older=rows[0]['id']//KEY>0 if rows else False
    conn.close()
    return {'status':status,'reset':reset,'size':size,'start':start,'end':end,'has_older':older,'rows':rows}
def answer():
    try: out=main()
    except Refused as refusal: out={'format':str(refusal)}
    # Every answer, a refusal or a missing session too, must describe the
    # process still in the pane: one that changed mid-read gives no answer.
    if not out.get('changed') and identity()[0]!=expect: return {'changed':True}
    return out
try:
    sys.stdout.buffer.write(dump(answer()).encode())
except Exception:
    sys.exit(1)
