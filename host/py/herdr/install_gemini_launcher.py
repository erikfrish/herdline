# Fixed installer, executed as the connected SSH account. No agent is launched.
# `status`, `install` (one JSON line on stdin, `-`: {file name: base64 body}
# of the bundled wrapper.js, sidecar.js and hook.js) or `uninstall` of
# Herdline's Gemini CLI launcher and session hook, reported as one JSON line.
#
# Install stages ~/.herdline/gemini/{package.json,wrapper.js,sidecar.js,
# hook.js,bundle.path} and a launcher ~/.local/bin/gemini (a CommonJS stub
# that imports wrapper.js, so Herdr sees `node <dir>/gemini`), then adds, next
# to whatever hooks the user already has, SessionStart and SessionEnd handlers
# named herdline-session to ~/.gemini/settings.json. bundle.path is the pinned
# bundle/gemini.js of the first other `gemini` on the account's binary folders
# (only gemini-cli SUPPORTED is accepted: the launcher imports that bundle).
# A `gemini` already in ~/.local/bin that is not ours is never replaced.
# The settings file is backed up once to settings.json.herdline-backup before
# the first change and written atomically; other hooks and keys are never
# touched. Uninstall removes exactly what install added.
import base64
import glob
import json
import os
import shutil
import stat
import sys

SUPPORTED = '0.68.0'
FILES = ('wrapper.js', 'sidecar.js', 'hook.js')
MARK = '// herdline-gemini-launcher'
HANDLER = 'herdline-session'
TIMEOUT = 5000
EVENTS = ('SessionStart', 'SessionEnd')
PACKAGE = '{"type":"module"}\n'


def paths(home):
    folder = os.path.join(home, '.herdline', 'gemini')
    return {
        'dir': folder,
        'shim': os.path.join(home, '.local', 'bin', 'gemini'),
        'settings': os.path.join(home, '.gemini', 'settings.json'),
        'hook': os.path.join(folder, 'hook.js'),
        'bundle': os.path.join(folder, 'bundle.path'),
    }


def stub(folder):
    return '#!/usr/bin/env node\n%s\nimport(%s).catch((error) => {\n  console.error(error);\n  process.exit(1);\n});\n' % (
        MARK, json.dumps('file://' + os.path.join(folder, 'wrapper.js')))


def is_ours_file(path):
    try:
        with open(path) as handle:
            return MARK in handle.read(512)
    except (OSError, UnicodeDecodeError):
        return False


def handler(hook):
    return {'name': HANDLER, 'type': 'command', 'command': "node '%s'" % hook, 'timeout': TIMEOUT}


def ours(entry):
    return isinstance(entry, dict) and entry.get('name') == HANDLER


def load(settings):
    try:
        with open(settings) as handle:
            raw = handle.read()
    except FileNotFoundError:
        return None, ''
    value = json.loads(raw)
    if not isinstance(value, dict):
        raise ValueError('settings.json is not an object')
    return value, raw


def dump(value, raw):
    text = json.dumps(value, indent=2, ensure_ascii=False)
    return text + ('\n' if raw.endswith('\n') or not raw else '')


def write_atomic(path, text, mode):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = '%s.herdline-%d.tmp' % (path, os.getpid())
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, mode)
    with os.fdopen(fd, 'w') as out:
        out.write(text)
    os.replace(tmp, path)


def groups_of(settings_value, event):
    hooks = settings_value.get('hooks')
    groups = hooks.get(event) if isinstance(hooks, dict) else None
    return groups if isinstance(groups, list) else []


def hook_state(settings_value, hook):
    states = []
    for event in EVENTS:
        found = [h for g in groups_of(settings_value, event) if isinstance(g, dict) and isinstance(g.get('hooks'), list)
                 for h in g['hooks'] if ours(h)]
        states.append('absent' if not found else 'installed' if found == [handler(hook)] else 'outdated')
    if all(s == 'installed' for s in states):
        return 'installed'
    return 'absent' if all(s == 'absent' for s in states) else 'outdated'


def add(settings_value, hook):
    hooks = settings_value.setdefault('hooks', {})
    if not isinstance(hooks, dict):
        raise ValueError('hooks is not an object')
    for event in EVENTS:
        groups = hooks.setdefault(event, [])
        if not isinstance(groups, list):
            raise ValueError('%s hooks are not a list' % event)
        placed = False
        for group in groups:
            if not isinstance(group, dict) or not isinstance(group.get('hooks'), list):
                continue
            for index, entry in enumerate(group['hooks']):
                if ours(entry):
                    group['hooks'][index] = None if placed else handler(hook)
                    placed = True
            group['hooks'] = [e for e in group['hooks'] if e is not None]
        if not placed:
            groups.append({'hooks': [handler(hook)]})


def remove(settings_value):
    hooks = settings_value.get('hooks')
    if not isinstance(hooks, dict):
        return
    for event in EVENTS:
        groups = hooks.get(event)
        if not isinstance(groups, list):
            continue
        kept = []
        for group in groups:
            if isinstance(group, dict) and isinstance(group.get('hooks'), list):
                before = len(group['hooks'])
                group['hooks'] = [e for e in group['hooks'] if not ours(e)]
                if before and not group['hooks']:
                    continue
            kept.append(group)
        if kept:
            hooks[event] = kept
        else:
            del hooks[event]
    if not hooks:
        del settings_value['hooks']


def search_dirs(home):
    found = [os.path.join(home, '.bun', 'bin'), os.path.join(home, '.local', 'bin')]
    found += os.environ.get('PATH', '').split(':')
    found += [os.path.join(home, '.npm-global', 'bin'), '/usr/local/bin', '/usr/bin']
    found += sorted(glob.glob(os.path.join(home, '.nvm', 'versions', 'node', '*', 'bin')))
    return [d for d in found if d.startswith('/')]


def real_gemini(home, shim):
    """The first `gemini` that is not our launcher, realpath'd; None when there is none."""
    for folder in search_dirs(home):
        candidate = os.path.join(folder, 'gemini')
        if not (os.path.isfile(candidate) and os.access(candidate, os.X_OK)) or is_ours_file(candidate):
            continue
        return os.path.realpath(candidate)
    return None


def bundle_of(real):
    """(bundle/gemini.js, version) of the install `real` belongs to; raises ValueError when not supported."""
    here = os.path.dirname(real)
    while True:
        bundle = os.path.join(here, 'bundle', 'gemini.js')
        if os.path.isfile(bundle):
            break
        if os.path.basename(real) == 'gemini.js' and os.path.basename(here) == 'bundle':
            bundle = real
            break
        parent = os.path.dirname(here)
        if parent == here:
            raise ValueError('The bundle/gemini.js of %s was not found.' % real)
        here = parent
    package = os.path.join(os.path.dirname(os.path.dirname(bundle)), 'package.json')
    try:
        with open(package) as handle:
            version = json.load(handle).get('version')
    except (OSError, ValueError):
        version = None
    if version != SUPPORTED:
        raise ValueError('Gemini CLI %s is installed; the launcher supports only %s.' % (version or 'of unknown version', SUPPORTED))
    return bundle, version


def reply(state, where, message='', bundle=None):
    print(json.dumps({'state': state, 'path': where['shim'], 'dir': where['dir'], 'bundle': bundle,
                      'events': list(EVENTS), 'message': message}))


def read_text(path):
    try:
        with open(path) as handle:
            return handle.read()
    except OSError:
        return None


def status(where, value):
    folder = where['dir']
    value = value or {}
    shim_text = read_text(where['shim'])
    mine = shim_text is not None and MARK in shim_text
    staged = all(os.path.isfile(os.path.join(folder, name)) for name in FILES + ('package.json',))
    recorded = (read_text(where['bundle']) or '').strip()
    hooks = hook_state(value, where['hook'])
    if not staged and not mine and not recorded and hooks == 'absent':
        return 'absent'
    if not (staged and mine and shim_text == stub(folder) and os.path.isfile(recorded)) or hooks != 'installed':
        return 'outdated'
    config = value.get('hooksConfig')
    if isinstance(config, dict) and config.get('enabled') is False:
        return 'disabled'
    return 'installed'


def main(argv, stdin):
    action = argv[0] if argv else ''
    if action not in ('status', 'install', 'uninstall'):
        sys.exit('usage: status | install - | uninstall')
    home = os.path.realpath(os.environ['HOME'])
    where = paths(home)
    try:
        value, raw = load(where['settings'])
    except (ValueError, OSError) as error:
        reply('error', where, 'Gemini settings could not be read: %s. Nothing was changed.' % error)
        return
    if action == 'status':
        reply(status(where, value), where, bundle=(read_text(where['bundle']) or '').strip() or None)
        return
    if action == 'install':
        existing = read_text(where['shim'])
        if existing is not None and MARK not in existing:
            reply('error', where, '%s is not Herdline\'s launcher and was not replaced. Nothing was changed.' % where['shim'])
            return
        try:
            bodies = json.loads(stdin.read())
            payload = {name: base64.b64decode(bodies[name], validate=True).decode() for name in FILES}
        except (ValueError, KeyError, TypeError):
            sys.exit('The launcher payload is not the bundled scripts.')
        if not payload['wrapper.js'].startswith('// Herdline'):
            sys.exit('The launcher payload is not the bundled scripts.')
        real = real_gemini(home, where['shim'])
        if real is None:
            reply('error', where, 'No gemini command was found on this account. Nothing was changed.')
            return
        try:
            bundle, _ = bundle_of(real)
        except ValueError as error:
            reply('error', where, '%s Nothing was changed.' % error)
            return
        folder = where['dir']
        try:
            add(value if value is not None else {}, where['hook'])
        except ValueError as error:
            reply('error', where, 'Gemini settings have an unexpected shape: %s. Nothing was changed.' % error)
            return
        for name in FILES:
            write_atomic(os.path.join(folder, name), payload[name], 0o600)
        write_atomic(os.path.join(folder, 'package.json'), PACKAGE, 0o600)
        write_atomic(where['bundle'], bundle + '\n', 0o600)
        write_atomic(where['shim'], stub(folder), 0o755)
        os.chmod(where['shim'], 0o755)
        backup = where['settings'] + '.herdline-backup'
        if value is not None and not os.path.exists(backup):
            write_atomic(backup, raw, stat.S_IMODE(os.stat(where['settings']).st_mode))
        value = value if value is not None else {}
        add(value, where['hook'])
        again, raw_again = load(where['settings'])
        if raw_again != raw:
            value = again if again is not None else {}
            add(value, where['hook'])
            raw = raw_again
        mode = stat.S_IMODE(os.stat(where['settings']).st_mode) if os.path.exists(where['settings']) else 0o600
        write_atomic(where['settings'], dump(value, raw), mode)
        reply('installed', where, bundle=bundle)
        return
    created = []
    if value is not None:
        remove(value)
        if value or os.path.exists(where['settings'] + '.herdline-backup'):
            write_atomic(where['settings'], dump(value, raw), stat.S_IMODE(os.stat(where['settings']).st_mode))
        else:
            os.unlink(where['settings'])
            created.append(os.path.dirname(where['settings']))
    if is_ours_file(where['shim']):
        os.unlink(where['shim'])
    shutil.rmtree(where['dir'], ignore_errors=True)
    # Folders install may have made, removed only while empty.
    for folder in created + [os.path.dirname(where['dir']), os.path.dirname(where['shim'])]:
        try:
            os.rmdir(folder)
        except OSError:
            pass
    reply('absent', where)


if __name__ == '__main__':
    main(sys.argv[1:], sys.stdin)
