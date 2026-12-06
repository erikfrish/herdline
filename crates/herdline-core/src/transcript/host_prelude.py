import json, subprocess, sys
expect, opts, report = json.loads(sys.argv[1]), json.loads(sys.argv[2]), sys.argv[3]

class Refused(Exception): pass

def dump(value): return json.dumps(value,separators=(',',':'),ensure_ascii=False)

def inside(root,path): return os.path.commonpath([root,path])==root

# A watch read (options `{"watch":true}`): where this read would come from,
# for the host watcher (watch.rs) to follow. A path not there yet is no
# watch: the phone asks again.
def watching(path):
    if not os.path.lexists(path): return {'error':'missing'}
    return {'watch':path}

# Herdr's pane and process reports, as Rust's `script()` prints them: `@@pane`,
# the pane JSON, `@@proc`, the process JSON. 65536 is Rust's HEADER_ROOM.
# `lenient` reads an unreadable process report as an empty one.
def read_pane(report,lenient):
    result=subprocess.run(['/bin/sh','-c',report],stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=20)
    raw=result.stdout
    if result.returncode or len(raw)>65536 or not raw.startswith(b'@@pane\n'): raise ValueError('report')
    first,proc=raw[len(b'@@pane\n'):].split(b'\n@@proc\n',1)
    pane=json.loads(first)['result']['pane']
    if not lenient: return pane,json.loads(proc).get('result',{}).get('process_info',{})
    try: process=json.loads(proc).get('result',{}).get('process_info',{})
    except ValueError: process={}
    return pane,process

# Rust's `foreground_pid`: the first foreground process named in `names`, else
# the first Node runtime whose script (first non-option argument after argv[0])
# has a file stem in `names` or a path ending in the npm package `entry`.
NODE_NAMES=('node','node-MainThread','nodejs','bun')
def node_launch(p,names,entry=()):
    argv=p.get('argv')
    if p.get('name') not in NODE_NAMES or not isinstance(argv,list): return False
    script=next((a for a in argv[1:] if isinstance(a,str) and not a.startswith('-')),None)
    if script is None: return False
    parts=[x.lower() for x in script.replace('\\','/').split('/') if x]
    if not parts: return False
    stem=parts[-1]
    for ext in ('.js','.mjs','.cjs'):
        if stem.endswith(ext): stem=stem[:-len(ext)]; break
    return stem in [n.lower() for n in names] or (bool(entry) and tuple(parts[-len(entry):])==tuple(e.lower() for e in entry))

def foreground_pid(fg,names,entry=()):
    p=next((p for p in fg if p.get('name') in names),None) or next((p for p in fg if node_launch(p,names,entry)),None)
    return p.get('pid') if p else None

# Rust's Identity as the agent's own session reference names it.
def herdr_identity(pane,pid,agent):
    ref=pane['agent_session']
    return {'pane_id':pane['pane_id'],'terminal_id':pane['terminal_id'],'pid':pid,'path':ref['value'],'agent':ref['agent'],'source':ref.get('source','herdr:'+agent),'kind':ref['kind']}
