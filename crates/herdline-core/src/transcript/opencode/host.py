import base64, hashlib, json, os, sqlite3, subprocess, sys, urllib.parse
LIMIT=200
MAX_LINE=1048576
MAX_IMAGE=20971520

def identity():
    pane,process=read_pane(report,False)
    pid=next((p.get('pid') for p in process.get('foreground_processes',[]) if p.get('name')=='opencode'),None)
    got=herdr_identity(pane,pid,'opencode')
    return got,pane.get('agent_status','unknown')

def file_parts(row):
    refs=list(row['data'].get('files') or [])
    for part in row['parts']:
        data=part.get('data') or part
        if part.get('type')=='tool' or data.get('type')=='tool':
            refs.extend(x for x in data.get('state',{}).get('content',[]) if x.get('type')=='file')
    return refs

def main():
    got,status=identity()
    if got!=expect or got['agent']!='opencode' or got['kind']!='id' or not got['pid']: return {'changed':True}
    # The store from this shell's own HOME, XDG_DATA_HOME and OPENCODE_DB; no
    # other process's environment is read. An agent started with values this
    # shell lacks is not found here, never guessed.
    env=os.environ
    home=os.path.realpath(env['HOME'])
    data=os.path.realpath(os.path.join(env.get('XDG_DATA_HOME') or os.path.join(home,'.local','share'),'opencode'))
    name=env.get('OPENCODE_DB') or 'opencode.db'
    if name==':memory:': raise ValueError('memory')
    db=os.path.realpath(os.path.join(data,name))
    if os.path.commonpath([home,data,db])!=home or os.path.commonpath([data,db])!=data: raise ValueError('root')
    if not os.path.isfile(db): raise ValueError('db')
    conn=sqlite3.connect('file:'+urllib.parse.quote(db,safe='/')+'?mode=ro',uri=True,timeout=5)
    conn.execute('PRAGMA query_only=ON')
    conn.execute('BEGIN')
    sid=expect['path']
    if conn.execute('SELECT 1 FROM session_v2 WHERE id=?',(sid,)).fetchone() is None: return {'changed':True}
    def row(value):
        mid,kind,seq,created,raw=value
        if len(raw)>MAX_LINE: raise OverflowError()
        content=json.loads(raw)
        parts=[]
        for tag,cid,body in conn.execute('SELECT type,call_id,data FROM session_part WHERE session_id=? AND message_id=? ORDER BY ordinal',(sid,mid)):
            if len(body)>MAX_LINE: raise OverflowError()
            parts.append({'type':tag,'call_id':cid,'data':json.loads(body)})
        if not parts:
            parts=content.get('content') or []
        return {'id':mid,'type':kind,'seq':seq,'time_created':created,'data':content,'parts':parts}
    mode=opts['mode']
    if mode=='media':
        value=conn.execute('SELECT id,type,seq,time_created,data FROM session_message WHERE session_id=? AND seq=?',(sid,int(opts['seq']))).fetchone()
        if value is None or value[0]!=opts.get('entry'): answer={'error':'moved'}
        else:
            refs=file_parts(row(value)); part=int(opts['part'])
            if part<0 or part>=len(refs): answer={'error':'moved'}
            else:
                ref=refs[part]; uri=ref.get('uri',''); claimed=opts.get('blob')
                if uri.startswith('media:'):
                    hash=uri[6:]
                    if hash!=claimed or len(hash)!=64 or any(c not in '0123456789abcdef' for c in hash): answer={'error':'moved'}
                    else:
                        value=conn.execute('SELECT data FROM blob WHERE hash=? AND bytes<=?',(hash,MAX_IMAGE)).fetchone()
                        if value is None: answer={'error':'missing'}
                        elif hashlib.sha256(value[0]).hexdigest()!=hash: answer={'error':'corrupt'}
                        else: answer={'data':base64.b64encode(value[0]).decode()}
                elif claimed: answer={'error':'moved'}
                else:
                    encoded=ref.get('data')
                    if not isinstance(encoded,str): answer={'error':'unsupported'}
                    elif len(encoded)>MAX_IMAGE*4//3+4: answer={'error':'too_large'}
                    else: answer={'data':encoded}
    else:
        cursor=int(opts.get('cursor',0))
        size=conn.execute('SELECT COALESCE(MAX(seq),0)+1 FROM session_message WHERE session_id=?',(sid,)).fetchone()[0]
        reset=mode=='tail' or (mode=='after' and cursor>size)
        select='SELECT id,type,seq,time_created,data FROM session_message WHERE session_id=?'
        if reset:
            found=conn.execute(select+' ORDER BY seq DESC LIMIT ?',(sid,LIMIT)).fetchall()[::-1]
        elif mode=='before':
            found=conn.execute(select+' AND seq<? ORDER BY seq DESC LIMIT ?',(sid,cursor,LIMIT)).fetchall()[::-1]
        else:
            # Reread the last loaded message, never jump to a later tail past a backlog.
            found=conn.execute(select+' AND seq>=? ORDER BY seq LIMIT ?',(sid,max(1,cursor-1),LIMIT)).fetchall()
        rows=[]; used=0
        for value in found:
            normalized=row(value)
            packed=json.dumps(normalized,separators=(',',':'))
            if used+len(packed.encode())>1572864:
                if not rows: raise OverflowError()
                break
            used+=len(packed.encode()); rows.append(normalized)
        start=rows[0]['seq'] if rows else cursor
        end=rows[-1]['seq']+1 if rows else cursor
        if reset and not rows: start=end=size
        older=bool(conn.execute('SELECT 1 FROM session_message WHERE session_id=? AND seq<? LIMIT 1',(sid,start)).fetchone())
        answer={'status':status,'reset':reset,'size':size,'start':start,'end':end,'has_older':older,'rows':rows}
    conn.close()
    after,_=identity()
    if after!=expect: return {'changed':True}
    return answer
try:
    print(json.dumps(main(),separators=(',',':')))
except OverflowError:
    print('{"too_large":true}')
except Exception:
    sys.exit(1)
