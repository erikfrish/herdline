# Fixed installer, executed as the connected SSH account. No agent is launched.
# `status`, `install` (the hook script as one base64 line on stdin, `-`) or
# `uninstall` of the Herdline hook in Claude Code's user settings
# (~/.claude/settings.json), reported as one JSON line on stdout.
#
# Install writes ~/.claude/hooks/herdline-claude-hook.py and adds, next to
# whatever hooks the user already has, two handlers whose command names that
# script (the marker, as herdr's own hook is marked by its script path):
#   PermissionRequest  matcher "*"                  timeout 300
#   PreToolUse         matcher "AskUserQuestion"    timeout 300
# Other hooks and keys are never touched. The settings file is backed up once
# to settings.json.herdline-backup before the first change, and written
# atomically next to the file it names, so a settings.json that is a symlink
# (a dotfiles repo) stays one. Uninstall removes exactly those handlers (and the
# matcher groups, event keys and file they leave empty) and the script. A script
# older than VERSION is reported `outdated`.
import base64
import json
import os
import secrets
import stat
import sys

SCRIPT = 'herdline-claude-hook.py'
VERSION = 2  # the bundled script's HERDLINE_INTEGRATION_VERSION
TIMEOUT = 300
EVENTS = (('PermissionRequest', '*'), ('PreToolUse', 'AskUserQuestion'))


def paths(home):
    folder = os.path.join(home, '.claude')
    return (folder, os.path.join(folder, 'settings.json'), os.path.join(folder, 'hooks', SCRIPT))


def handler(script):
    quoted = "'" + script.replace("'", "'\\''") + "'"
    return {'type': 'command', 'command': 'python3 ' + quoted, 'timeout': TIMEOUT}


def script_version(script):
    """The installed script's HERDLINE_INTEGRATION_VERSION, 0 when unreadable."""
    try:
        with open(script) as handle:
            head = handle.read(512)
    except OSError:
        return 0
    for line in head.splitlines():
        if line.startswith('# HERDLINE_INTEGRATION_VERSION='):
            value = line.partition('=')[2].strip()
            return int(value) if value.isdigit() else 0
    return 0


def ours(entry):
    return isinstance(entry, dict) and isinstance(entry.get('command'), str) and SCRIPT in entry['command']


def owned(path):
    """Refuse a file another account owns; a missing one is fine."""
    try:
        if os.stat(path).st_uid != os.geteuid():
            raise ValueError('%s is not owned by this account' % path)
    except FileNotFoundError:
        pass


def load(settings):
    owned(settings)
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
    tmp = '%s.herdline-%s.tmp' % (path, secrets.token_hex(12))
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, mode)
    try:
        with os.fdopen(fd, 'w') as out:
            out.write(text)
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def groups_of(settings_value, event):
    hooks = settings_value.get('hooks')
    groups = hooks.get(event) if isinstance(hooks, dict) else None
    return groups if isinstance(groups, list) else []


def installed(settings_value, script):
    """'absent', 'installed' or 'outdated' (a handler of ours that is not the current one)."""
    states = []
    for event, matcher in EVENTS:
        found = [h for g in groups_of(settings_value, event) if isinstance(g, dict) and isinstance(g.get('hooks'), list)
                 for h in g['hooks'] if ours(h)]
        if not found:
            states.append('absent')
        elif found == [handler(script)]:
            states.append('installed')
        else:
            states.append('outdated')
    if all(s == 'installed' for s in states):
        return 'installed'
    if all(s == 'absent' for s in states):
        return 'absent'
    return 'outdated'


def add(settings_value, script):
    hooks = settings_value.setdefault('hooks', {})
    if not isinstance(hooks, dict):
        raise ValueError('hooks is not an object')
    for event, matcher in EVENTS:
        groups = hooks.setdefault(event, [])
        if not isinstance(groups, list):
            raise ValueError('%s hooks are not a list' % event)
        placed = False
        for group in groups:
            if not isinstance(group, dict) or not isinstance(group.get('hooks'), list):
                continue
            for index, entry in enumerate(group['hooks']):
                if ours(entry):
                    if placed:
                        group['hooks'][index] = None
                    else:
                        group['hooks'][index] = handler(script)
                        placed = True
            group['hooks'] = [e for e in group['hooks'] if e is not None]
        if not placed:
            groups.append({'matcher': matcher, 'hooks': [handler(script)]})


def remove(settings_value):
    hooks = settings_value.get('hooks')
    if not isinstance(hooks, dict):
        return
    for event, _ in EVENTS:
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


def reply(state, script, message=''):
    print(json.dumps({'state': state, 'path': script, 'events': [e for e, _ in EVENTS], 'message': message}))


def main(argv, stdin):
    action = argv[0] if argv else ''
    if action not in ('status', 'install', 'uninstall'):
        sys.exit('usage: status | install - | uninstall')
    home = os.path.realpath(os.environ['HOME'])
    folder, settings, script = paths(home)
    settings = os.path.realpath(settings)
    try:
        value, raw = load(settings)
    except (ValueError, OSError) as error:
        reply('error', script, 'Claude settings could not be read: %s. Nothing was changed.' % error)
        return
    try:
        owned(script)
    except ValueError as error:
        reply('error', script, '%s. Nothing was changed.' % error)
        return
    if action == 'status':
        state = installed(value or {}, script) if os.path.exists(script) or value else 'absent'
        if state == 'installed' and script_version(script) < VERSION:
            state = 'outdated'
        if state == 'installed' and (value or {}).get('disableAllHooks') is True:
            state = 'disabled'
        reply(state, script)
        return
    if action == 'install':
        payload = base64.b64decode(stdin.read().strip(), validate=True)
        if not payload.startswith(b'#!/usr/bin/env python3'):
            sys.exit('The hook payload is not the bundled script.')
        os.makedirs(os.path.dirname(script), exist_ok=True)
        write_atomic(script, payload.decode(), 0o700)
        os.chmod(script, 0o700)
        backup = settings + '.herdline-backup'
        if value is not None and not os.path.exists(backup):
            write_atomic(backup, raw, stat.S_IMODE(os.stat(settings).st_mode))
        value = value if value is not None else {}
        try:
            add(value, script)
        except ValueError as error:
            reply('error', script, 'Claude settings have an unexpected shape: %s. Nothing was changed.' % error)
            return
        # Claude rewrites this file too: read it again right before writing.
        again, raw_again = load(settings)
        if raw_again != raw:
            value = again if again is not None else {}
            add(value, script)
            raw = raw_again
        mode = stat.S_IMODE(os.stat(settings).st_mode) if os.path.exists(settings) else 0o600
        write_atomic(settings, dump(value, raw), mode)
        reply('installed', script)
        return
    if value is not None:
        remove(value)
        if value or os.path.exists(settings + '.herdline-backup'):
            write_atomic(settings, dump(value, raw), stat.S_IMODE(os.stat(settings).st_mode))
        else:
            # Install created the file: remove it again.
            os.unlink(settings)
    try:
        os.unlink(script)
    except FileNotFoundError:
        pass
    reply('absent', script)


if __name__ == '__main__':
    main(sys.argv[1:], sys.stdin)
