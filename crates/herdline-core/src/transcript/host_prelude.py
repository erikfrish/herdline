import json, subprocess, sys
expect, opts, report = json.loads(sys.argv[1]), json.loads(sys.argv[2]), sys.argv[3]

class Refused(Exception): pass

def dump(value): return json.dumps(value,separators=(',',':'),ensure_ascii=False)

def inside(root,path): return os.path.commonpath([root,path])==root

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

# Rust's Identity as the agent's own session reference names it.
def herdr_identity(pane,pid,agent):
    ref=pane['agent_session']
    return {'pane_id':pane['pane_id'],'terminal_id':pane['terminal_id'],'pid':pid,'path':ref['value'],'agent':ref['agent'],'source':ref.get('source','herdr:'+agent),'kind':ref['kind']}
