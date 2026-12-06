import base64, hashlib, json, os, re, stat, subprocess, sys
expect, report = json.loads(sys.argv[1]), sys.argv[2]
# A watch read: the folder this read would come from, for watch.rs.
WATCH = sys.argv[3:] == ['watch']
MAX_FILE = 32 * 1024 * 1024
MAX_META = 1024 * 1024
MAX_ROWS = 65535
SAFE = re.compile(r'[A-Za-z0-9_-]{1,128}')
class Refused(Exception): pass

NODE_NAMES = ('node', 'node-MainThread', 'nodejs', 'bun')
ENTRY = ('@letta-ai', 'letta-code', 'letta.js')
def letta(p):
    if p.get('name') == 'letta': return True
    argv = p.get('argv')
    if p.get('name') not in NODE_NAMES or not isinstance(argv, list): return False
    script = next((a for a in argv[1:] if isinstance(a, str) and not a.startswith('-')), None)
    if script is None: return False
    parts = [x.lower() for x in script.replace('\\', '/').split('/') if x]
    if not parts: return False
    stem = parts[-1]
    for ext in ('.js', '.mjs', '.cjs'):
        if stem.endswith(ext): stem = stem[:-len(ext)]; break
    return stem == 'letta' or tuple(parts[-len(ENTRY):]) == ENTRY

def identity():
    got = subprocess.run(['/bin/sh', '-c', report], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=20)
    raw = got.stdout
    if got.returncode or len(raw) > 65536 or not raw.startswith(b'@@pane\n'): raise Refused('changed')
    first, process = raw[len(b'@@pane\n'):].split(b'\n@@proc\n', 1)
    pane = json.loads(first)['result']['pane']
    ref = pane.get('agent_session') or {}
    processes = json.loads(process).get('result', {}).get('process_info', {}).get('foreground_processes') or []
    matches = [p for p in processes if isinstance(p, dict) and p.get('pid') == expect.get('pid') and letta(p)]
    current = {'pane_id':pane['pane_id'], 'terminal_id':pane['terminal_id'], 'pid':expect.get('pid'), 'agent':ref.get('agent'), 'kind':ref.get('kind'), 'path':ref.get('value'), 'source':ref.get('source', 'herdr:letta')}
    if len(matches) != 1 or current != expect: raise Refused('changed')
    return pane.get('agent_status', 'unknown')

def root():
    home = os.path.realpath(os.environ['HOME'])
    config = os.environ.get('LETTA_CONFIG_DIR', '').strip()
    value = os.environ.get('LETTA_LOCAL_BACKEND_DIR')
    path = value if value is not None else os.path.join(config or os.path.join(home, '.letta'), 'lc-local-backend')
    if not os.path.isabs(path) or any(ord(c) < 32 for c in path): raise Refused('unconfined')
    canonical = os.path.realpath(path)
    if canonical == home or os.path.commonpath([home, canonical]) != home: raise Refused('outside_home')
    if canonical != path: raise Refused('unconfined')
    return path

def private_directory(path):
    node = os.lstat(path)
    if not stat.S_ISDIR(node.st_mode) or node.st_uid != os.getuid() or node.st_mode & 0o077: raise Refused('unconfined')

def directory_fd(path):
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_DIRECTORY
    fd = os.open('/', flags)
    try:
        for component in path.split('/')[1:]:
            if not component or component in ('.', '..'): raise Refused('unconfined')
            child = os.open(component, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        return fd
    except BaseException:
        os.close(fd)
        raise

def read_file(folder, name, limit):
    # Walk all ancestors through descriptors; a replaced symlink is never followed.
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
    directory = directory_fd(folder)
    try:
        node = os.fstat(directory)
        if node.st_uid != os.getuid() or node.st_mode & 0o077: raise Refused('unconfined')
        fd = os.open(name, flags, dir_fd=directory)
    finally:
        os.close(directory)
    with os.fdopen(fd, 'rb') as handle:
        before = os.fstat(handle.fileno())
        if not stat.S_ISREG(before.st_mode) or before.st_uid != os.getuid() or before.st_mode & 0o077 or before.st_nlink != 1: raise Refused('unconfined')
        if before.st_size > limit: raise Refused('too_large')
        data = handle.read(limit + 1)
        after = os.fstat(handle.fileno())
        if len(data) > limit: raise Refused('too_large')
        if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) != (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns): raise Refused('changed')
        return data

def reference():
    sid = expect.get('path')
    if expect.get('agent') != 'letta' or expect.get('kind') != 'id' or not isinstance(sid, str): raise Refused('format')
    if sid.startswith('default:'):
        agent = sid[len('default:'):]
        if not SAFE.fullmatch(agent): raise Refused('format')
        return 'default', agent, sid
    if not SAFE.fullmatch(sid): raise Refused('format')
    return sid, None, 'conversation:' + sid

def fold(data, record):
    if not data.endswith(b'\n'): raise Refused('format')
    lines = data.splitlines()
    if not lines: raise Refused('format')
    header = json.loads(lines[0])
    if not isinstance(header, dict) or header.get('type') != 'session' or header.get('version') != 3 or header.get('id') != record['id']: raise Refused('format')
    rows = {}
    for line in lines[1:]:
        value = json.loads(line)
        if not isinstance(value, dict) or value.get('type') not in ('message', 'compaction'): continue
        message = value.get('message')
        if not isinstance(message, dict) or not isinstance(message.get('id'), str): raise Refused('format')
        owner = record['agent_id'] if record['agent_id'] is not None else 'agent-free:' + record['id']
        if message.get('role') not in ('user', 'assistant', 'toolResult'): raise Refused('format')
        metadata = message.get('metadata') or {}
        if not isinstance(metadata, dict): raise Refused('format')
        if metadata.get('conversation_id', record['id']) != record['id'] or metadata.get('agent_id', owner) != owner: raise Refused('format')
        mid = message['id']
        rows.pop(mid, None)
        rows[mid] = value
        if len(rows) > MAX_ROWS: raise Refused('too_large')
    active = record.get('in_context_message_ids')
    if not isinstance(active, list) or any(not isinstance(mid, str) for mid in active): raise Refused('format')
    # This is Letta's own localTranscriptRowsResult order, including rewind/compaction.
    return [rows[mid] for mid in active if mid in rows] if active else list(rows.values())

def main():
    status = identity()
    sid, agent, key = reference()
    storage = root()
    private_directory(storage)
    conversations = os.path.join(storage, 'conversations')
    private_directory(conversations)
    folder = os.path.join(conversations, base64.urlsafe_b64encode(key.encode()).decode().rstrip('='))
    if os.path.realpath(folder) != folder: raise Refused('unconfined')
    private_directory(folder)
    if WATCH:
        # A trailing slash: the watcher follows every file in the folder, the
        # record and manifest as well as the messages.
        print(json.dumps({'watch':folder+'/'}))
        return
    manifest_bytes = read_file(folder, 'manifest.json', MAX_META)
    manifest = json.loads(manifest_bytes)
    if manifest.get('schema_version') != 2 or manifest.get('message_format') != 'pi-session-entry-jsonl' or manifest.get('provider_stack') != 'pi-ai': raise Refused('format')
    record_bytes = read_file(folder, 'conversation.json', MAX_META)
    record = json.loads(record_bytes)
    if not isinstance(record, dict) or record.get('id') != sid or not isinstance(record.get('agent_id'), (str, type(None))) or (agent is not None and record.get('agent_id') != agent): raise Refused('format')
    if record['agent_id'] is None and record.get('agent_free') is not True: raise Refused('format')
    data = read_file(folder, 'messages.jsonl', MAX_FILE)
    rows = fold(data, record)
    if read_file(folder, 'conversation.json', MAX_META) != record_bytes or read_file(folder, 'manifest.json', MAX_META) != manifest_bytes: raise Refused('changed')
    identity()
    digest = hashlib.sha256(record_bytes + b'\0' + manifest_bytes + b'\0' + data).hexdigest()
    answer = json.dumps({'status':status, 'stamp':int(digest[:9],16) or 1, 'rows':rows}, separators=(',', ':'))
    if len(answer.encode()) > MAX_FILE: raise Refused('too_large')
    print(answer)

try: main()
except Refused as error: print(json.dumps({'error':str(error)}))
except FileNotFoundError: print(json.dumps({'error':'missing'}))
except (ValueError, KeyError, TypeError): print(json.dumps({'error':'format'}))
except Exception: print(json.dumps({'error':'unconfined'}))
