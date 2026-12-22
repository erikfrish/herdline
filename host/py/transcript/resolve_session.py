"""Resolve only the current pane's session within known configured roots;
with --blob-store, the blob store of an OMP process instead; with
--core-verify, check a session file a herdr-core terminal's labels name.
Roots come from this shell's own environment and the arguments Herdr (or
herdr-core) reports for the pane's process; no other process's environment,
cmdline or cwd is read, so a root set only in the agent's environment is not
known here and never guessed."""
import glob
import json
import os
import re
import subprocess
import sys

class OutsideHome(ValueError):
    """A root or file the agent uses lies outside this user's home."""

# Only the variables a root comes from are taken from this shell's own
# environment.
WANTED = ('HOME', 'OMP_PROFILE', 'PI_PROFILE', 'PI_CONFIG_DIR', 'PI_CODING_AGENT_DIR', 'XDG_DATA_HOME', 'CLAUDE_CONFIG_DIR', 'CODEX_HOME')

# omp 18.18.8 (oh-my-pi 6e48274) reads --profile before anything else, in
# extractProfileFlags (coding-agent/src/cli/profile-bootstrap.ts:77-229), so
# a string flag's value is never a --profile and a subcommand's own flags are
# its own (args.ts:347-352 is only the fallback). Its tables, copied:
# STRING_SETTERS (cli/flag-tables.ts:133-301), OPTIONAL_FLAGS (:303-308),
# EXTENSION_SHADOWABLE_STRING_FLAGS (:324), VALUELESS_FLAGS (:352-380), and
# the command names and aliases (cli-commands.ts:27-326, LAUNCH_FLAG_COMMANDS
# :330).
STRING_FLAGS = {'--cwd', '--config', '--add-dir', '--mode', '--fork', '--provider', '--model', '--smol', '--slow', '--goal', '--plan', '--prewalk-into', '--plan-yolo-into', '--max-time', '--warn-cost', '--max-cost', '--service-tier', '--spinner-interval', '--max-fps', '--motion', '--api-key', '--system-prompt', '--system-prompt-template', '--append-system-prompt', '--provider-session-id', '--prompt-cache-key', '--session-dir', '--models', '--tools', '--thinking', '--export', '--hook', '--extension', '-e', '--trusted-extension', '--plugin-dir', '--skills', '--approval-mode'}
OPTIONAL_FLAGS = {'--resume', '-r', '--restore', '--session'}
SHADOWABLE_FLAGS = {'--plan'}
VALUELESS_FLAGS = {'--help', '--version', '--allow-home', '--continue', '--from-claude', '--from-codex', '--no-session', '--no-tools', '--no-lsp', '--no-pty', '--hide-thinking', '--advisor', '--wait-async', '--external-thinking', '--prewalk', '--no-prewalk', '--plan-yolo', '--print', '--print-thoughts', '--no-extensions', '--no-skills', '--no-rules', '--no-context-files', '--no-title', '--no-ui', '--auto-approve', '--yolo'}
COMMANDS = {'launch', 'acp', 'auth', 'auth-broker', 'auth-gateway', 'agents', 'anonymize', 'bench', 'browser-relay', 'cleanse', 'collab', 'commit', 'completions', '__complete', 'compress', 'config', 'dry-balance', 'find', 'gc', 'grep', 'gallery', 'git', 'grievances', 'images', 'img', 'if-bench', 'install', 'join', 'login', 'models', 'plugin', 'plugins', 'predict', 'ps', 'say', 'clip', 'play', 'share', 'session', 'setup', 'shell', 'zsh', 'bash', 'sh', 'read', 'render', 'skill', 'skills', 'ssh', 'stats', 'stream', 'update', 'usage', 'tiny-models', 'token', 'toks', 'ttsr', 'worktree', 'wt', 'search', 'q', 'web-search'}
LAUNCH_COMMANDS = {'launch', 'acp'}

def profile_flag(argv):
    """The last --profile omp itself takes from `argv` (its arguments, no
    program name), or None. A --profile or --alias with no value is an error
    omp exits on."""
    profile = None
    dispatch = True
    index = 0
    while index < len(argv):
        arg = argv[index]
        after = argv[index + 1] if index + 1 < len(argv) else None
        valued = after is not None and not after.startswith('-')
        if arg == '--':
            break
        if arg in ('--profile', '--alias'):
            if not after or after.startswith('-'):
                raise ValueError('flag')
            if arg == '--profile': profile = after
            index += 2
            continue
        if arg.startswith(('--profile=', '--alias=')):
            value = arg.partition('=')[2]
            if not value:
                raise ValueError('flag')
            if arg.startswith('--profile='): profile = value
            index += 1
            continue
        if arg in SHADOWABLE_FLAGS:
            dispatch = False
            index += 2 if valued else 1
        elif arg in STRING_FLAGS:
            dispatch = False
            index += 2
        elif arg in OPTIONAL_FLAGS:
            dispatch = False
            index += 2 if valued and after != '' else 1
        elif arg.startswith('--') and '=' not in arg and arg not in VALUELESS_FLAGS:
            # Possibly an extension's string flag: it takes a value-like next token.
            dispatch = False
            index += 2 if valued else 1
        else:
            # Only the first token can name a command; from it on, nothing
            # is a global flag (omp grep --profile x greps for --profile).
            if dispatch and arg in COMMANDS and arg not in LAUNCH_COMMANDS:
                break
            dispatch = False
            index += 1
    return profile

def environment():
    """The root variables of this shell's own environment."""
    return {key: os.environ[key] for key in WANTED if key in os.environ}

def arguments(processes, pid):
    """The argv Herdr's process-info reports for `pid`, or none."""
    entry = next((process for process in processes if isinstance(process, dict) and process.get('pid') == pid), {})
    argv = entry.get('argv')
    return argv if isinstance(argv, list) and all(isinstance(part, str) for part in argv) else []

def normalize_profile(name):
    name = (name or '').strip()
    if name == 'default': return ''
    if name and (not re.fullmatch(r'[a-z0-9][a-z0-9._-]{0,63}', name) or name.endswith('.') or re.match(r'^(con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\..*)?$', name, re.I)):
        raise ValueError('profile')
    return name

def omp_agent(env, argv, config):
    """The profile an OMP process with `env` and `argv` runs, and its
    PI_CODING_AGENT_DIR as OMP keeps it. The session roots and the blob
    store both come from here, so they never disagree."""
    from_env = env.get('OMP_PROFILE') if 'OMP_PROFILE' in env else env.get('PI_PROFILE')
    # The program, and for a bun or node launch its script, are not
    # omp's arguments (process.argv.slice(2)).
    start = 0 if not argv else 2 if os.path.basename(argv[0]) in ('bun', 'node') else 1
    flag = profile_flag(argv[start:])
    profile = normalize_profile(from_env if flag is None else flag)
    override = env.get('PI_CODING_AGENT_DIR')
    if not profile and override:
        def safe(name):
            try:
                return normalize_profile(name)
            except ValueError:
                return ''
        # dirs.ts:518-522: OMP drops a PI_CODING_AGENT_DIR derived from the
        # environment's profile, else PI_PROFILE's, even when a flag (as
        # --profile default) then runs without one. dirs.ts:133-139 compares
        # the raw value to path.join(os.homedir(), config, 'profiles', p,
        # 'agent'): no symlink is resolved.
        inherited = safe(from_env) or safe(env.get('PI_PROFILE'))
        derived = os.path.normpath(os.path.join(env.get('HOME') or home, config.lstrip('/'), 'profiles', inherited, 'agent')) if inherited else None
        if override == derived:
            override = None
    return profile, override

def blob_store(pid, blob_hash=None):
    """pi-utils getBlobsDir(), agentSubdir(undefined, 'blobs', 'data')
    (18.18.8): the profile's agent dir, or without one PI_CODING_AGENT_DIR,
    else ~/.omp/agent; an existing $XDG_DATA_HOME/omp (with a profile,
    .../profiles/<name>) takes its place. What it cannot pin down exactly
    (no such process in Herdr's report, PI_CONFIG_DIR, a relative value)
    raises ValueError; a store outside HOME, OutsideHome."""
    processes = report('pane', 'process-info', '--pane', pane).get('process_info', {}).get('foreground_processes', [])
    if not any(isinstance(process, dict) and process.get('pid') == pid for process in processes):
        raise ValueError('process')
    return argv_blob_store(arguments(processes, pid), blob_hash)

def argv_blob_store(argv, blob_hash=None):
    """blob_store for an OMP process run as `argv`. When both the XDG dir
    and legacy ~/.omp/agent exist, checks the preferred store first and
    falls back to the alternate confined store if `blob_hash` lives there."""
    env = environment()
    if env.get('PI_CONFIG_DIR'):
        raise ValueError('config')
    profile, override = omp_agent(env, argv, '.omp')
    xdg = env.get('XDG_DATA_HOME') or ''
    if xdg and not os.path.isabs(xdg):
        raise ValueError('relative')
    xdg = xdg or os.path.join(home, '.local', 'share')
    roots = []
    if profile:
        legacy = os.path.join(home, '.omp', 'profiles', profile, 'agent')
        modern = os.path.join(xdg, 'omp', 'profiles', profile)
        if os.path.exists(modern):
            roots.append(modern)
        roots.append(legacy)
    elif not override or override == os.path.join(home, '.omp', 'agent'):
        legacy = os.path.join(home, '.omp', 'agent')
        modern = os.path.join(xdg, 'omp')
        if os.path.exists(modern):
            roots.append(modern)
        roots.append(legacy)
    elif os.path.isabs(override):
        roots.append(override)
    else:
        raise ValueError('relative')
    stores = []
    for root in roots:
        store = os.path.realpath(os.path.join(root, 'blobs'))
        if not store.startswith(home + '/'):
            raise OutsideHome()
        if store not in stores:
            stores.append(store)
    if blob_hash:
        for store in stores:
            candidate = os.path.realpath(os.path.join(store, blob_hash))
            if candidate == os.path.join(store, blob_hash) and os.path.isfile(candidate):
                return store
    return stores[0]

def report(*args):
    result = subprocess.run([herdr, '--session', session, *args], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=20)
    if result.returncode or len(result.stdout) > 65536:
        raise ValueError('report')
    return json.loads(result.stdout)['result']

def absolute(path):
    # OMP, Claude and Codex never expand `~`: Node's path.resolve reads
    # `~/x` against the agent's cwd, so it is relative here too.
    if not os.path.isabs(path):
        raise ValueError('relative')
    canonical = os.path.realpath(path)
    if canonical == home:
        raise ValueError('home')
    if os.path.commonpath([home, canonical]) != home:
        raise OutsideHome()
    return canonical

def configured(path):
    # An override that is relative, or lands outside HOME, refuses only
    # itself: the default root and the other overrides still hold.
    try:
        return absolute(path)
    except ValueError:
        return None

def path_roots(agent, env, argv):
    """The session roots of an OMP or Pi process with `env` and `argv`."""
    roots = []
    def add(path):
        canonical = absolute(path)
        if canonical not in roots:
            roots.append(canonical)
    default = os.path.join(home, '.omp' if agent == 'omp' else '.pi', 'agent')
    add(os.path.join(default, 'sessions'))
    if agent == 'omp':
        config = env.get('PI_CONFIG_DIR') or '.omp'
        base = configured(os.path.join(home, config.lstrip('/')))
        profile, override = omp_agent(env, argv, config)
        if base:
            config_root = os.path.join(base, 'profiles', profile) if profile else base
            sessions = configured(os.path.join(config_root, 'agent', 'sessions'))
            if sessions: add(sessions)
        xdg = env.get('XDG_DATA_HOME') or os.path.join(home, '.local', 'share')
        data = configured(xdg) if xdg and (profile or not override) else None
        if data:
            app = os.path.join(data, 'omp')
            xdg_root = os.path.join(app, 'profiles', profile) if profile else app
            sessions = configured(os.path.join(xdg_root, 'sessions')) if os.path.isdir(xdg_root) else None
            if sessions: add(sessions)
        if not profile and override:
            sessions = configured(os.path.join(override, 'sessions'))
            if sessions: add(sessions)
    elif env.get('PI_CODING_AGENT_DIR'):
        sessions = configured(os.path.join(env['PI_CODING_AGENT_DIR'], 'sessions'))
        if sessions: add(sessions)
    return roots

def resolve():
    info = report('pane', 'get', pane)['pane']
    ref = info['agent_session']
    agent, kind, value = ref['agent'], ref['kind'], ref['value']
    if value != wanted:
        raise ValueError('changed')
    processes = report('pane', 'process-info', '--pane', pane).get('process_info', {}).get('foreground_processes', [])
    pid = next((process.get('pid') for process in processes if process.get('name') == agent), None)
    env = environment()
    argv = arguments(processes, pid) if isinstance(pid, int) and pid > 0 else []
    if agent in ('omp', 'pi') and kind == 'path':
        roots = path_roots(agent, env, argv)
        candidates = [value]
    elif kind == 'id':
        roots, candidates = id_candidates(agent, value, env)
    else:
        raise ValueError('agent')
    return only(agent, kind, pid, roots, candidates)

def id_candidates(agent, value, env):
    """The session roots of a Claude or Codex id and the files that may be it."""
    if agent == 'claude':
        roots = [absolute(os.path.join(absolute(env.get('CLAUDE_CONFIG_DIR') or os.path.join(home, '.claude')), 'projects'))]
        return roots, glob.glob(os.path.join(roots[0], '*', glob.escape(value) + '.jsonl'))
    if agent == 'codex':
        roots = [absolute(os.path.join(absolute(env.get('CODEX_HOME') or os.path.join(home, '.codex')), 'sessions'))]
        return roots, glob.glob(os.path.join(roots[0], '**', 'rollout-*-' + glob.escape(value) + '.jsonl'), recursive=True)
    raise ValueError('agent')

def only(agent, kind, pid, roots, candidates):
    valid = []
    for candidate in candidates:
        canonical = absolute(candidate)
        if not any(os.path.commonpath([root, canonical]) == root for root in roots):
            raise ValueError('unconfined')
        if os.path.isfile(canonical) and canonical.endswith('.jsonl'):
            valid.append(canonical)
        elif (agent == 'omp' and kind == 'path' and isinstance(pid, int) and pid > 0
              and canonical.endswith('.jsonl') and not os.path.lexists(candidate)
              and os.path.isdir(os.path.dirname(canonical))
              and any(os.path.isdir(root) and os.path.commonpath([root, canonical]) == root for root in roots)):
            # OMP allocates its exact path before lazily writing the first assistant turn.
            sys.exit(12)
    if len(valid) != 1:
        raise ValueError('ambiguous or missing')
    return valid[0]

def core_verify(agent, path, session_id, argv):
    """The session file a herdr-core terminal's labels name, confined to the
    agent's roots, whose header follows at most one OMP v1 title slot.
    Exits 12 while OMP has not written the file yet, 13 on another id."""
    if agent not in ('omp', 'pi'):
        raise ValueError('agent')
    roots = path_roots(agent, environment(), argv)
    canonical = absolute(path)
    if not canonical.endswith('.jsonl') or not any(os.path.commonpath([root, canonical]) == root for root in roots):
        raise ValueError('unconfined')
    if not os.path.lexists(path):
        if (agent == 'omp' and not os.path.islink(path)
                and os.path.isdir(os.path.dirname(canonical))
                and any(os.path.isdir(root) for root in roots)):
            sys.exit(12)
        raise ValueError('missing')
    if not os.path.isfile(canonical):
        raise ValueError('missing')
    with open(canonical, 'rb') as file:
        first = file.readline(65536)
        if not first.endswith(b'\n'):
            raise ValueError('incomplete session header')
        header = json.loads(first)
        if (agent == 'omp' and isinstance(header, dict)
                and header.get('type') == 'title' and header.get('v') == 1
                and all(isinstance(header.get(key), str) for key in ('title', 'updatedAt', 'pad'))):
            second = file.readline(65536)
            if not second.endswith(b'\n'):
                raise ValueError('incomplete session header')
            header = json.loads(second)
    if not isinstance(header, dict) or header.get('type') != 'session' or header.get('id') != session_id:
        sys.exit(13)
    return canonical

if sys.argv[1] == '--core-verify':
    # Run by native for a herdr-core terminal: 3 unconfined, 11 outside
    # HOME, 12 not written yet, 13 a header naming another session.
    agent, path, session_id, argv, home = sys.argv[2:]
    try:
        argv = json.loads(argv)
        if not isinstance(argv, list) or not all(isinstance(part, str) for part in argv):
            argv = []
        print(core_verify(agent, path, session_id, argv))
    except OutsideHome:
        sys.exit(11)
    except Exception:
        sys.exit(3)
elif sys.argv[1] == '--core-id':
    # Run by native for a herdr-core terminal whose Claude or Codex session
    # the host proved by id: 3 unconfined, 11 outside HOME.
    agent, value, home = sys.argv[2:]
    try:
        print(only(agent, 'id', None, *id_candidates(agent, value, environment())))
    except OutsideHome:
        sys.exit(11)
    except Exception:
        sys.exit(3)
elif sys.argv[1] == '--blob-store':
    # Run by the media read's shell: 3 is unconfined, any other failure an
    # unknown store, never a guessed one.
    herdr, session, pane, pid, home, *rest = sys.argv[2:]
    blob_hash = rest[0] if rest else None
    try:
        print(blob_store(int(pid), blob_hash))
    except OutsideHome:
        sys.exit(3)
    except Exception:
        sys.exit(9)
elif sys.argv[1] == '--core-blob-store':
    # The same for a herdr-core terminal whose foreground native checked.
    argv, home, *rest = sys.argv[2:]
    blob_hash = rest[0] if rest else None
    try:
        argv = json.loads(argv)
        if not isinstance(argv, list) or not all(isinstance(part, str) for part in argv):
            raise ValueError('argv')
        print(argv_blob_store(argv, blob_hash))
    except OutsideHome:
        sys.exit(3)
    except Exception:
        sys.exit(9)
else:
    herdr, session, pane, wanted, home = sys.argv[1:]
    try:
        print(resolve())
    except OutsideHome:
        sys.exit(11)
    except Exception:
        sys.exit(3)
