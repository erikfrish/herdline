#!/usr/bin/env python3
# installed by herdline
# HERDLINE_INTEGRATION_ID=claude
# HERDLINE_INTEGRATION_VERSION=2
#
# Claude Code command hook for the Herdline phone app. Registered for
# `PermissionRequest` (tool approvals) and `PreToolUse` with matcher
# `AskUserQuestion` (questions). It is fail-open: it exits 0 with no output,
# so Claude's own prompt runs as usual, unless
#   * the session runs in a Herdr pane (HERDR_ENV=1 and HERDR_PANE_ID) or in a
#     herdr-core terminal (HC_TERMINAL_ID, which names the terminal as
#     `core:<address>`: the core exports no pane), and
#   * a Herdline phone is attached to that pane:
#     ~/.herdline-chat/claude/panes/<pane>/attached was touched in the last
#     ATTACH_TTL seconds (the app touches it on every dialogs read of the
#     pane, so a phone watching one pane never holds another pane's prompts).
# When active it publishes the pending request as
#   ~/.herdline-chat/claude/panes/<pane>/<id>.json
# and waits for ~/.herdline-chat/claude/panes/<pane>/<id>.answer.json, written
# by the app's host script (agent_chat/claude_ctl.py). A timeout, a phone that
# detaches, or any error falls back to Claude's own prompt.
import json
import os
import re
import secrets
import stat
import sys
import time

VERSION = 2
ATTACH_TTL = 20.0  # several of the phone's dialogs reads, even on a slow link
WAIT = 270.0  # inside the 300 s timeout the installer registers
POLL = 0.2
MAX_DETAIL = 4000
MAX_QUESTIONS = 4


def root(env):
    return os.path.join(env.get('HOME') or os.path.expanduser('~'), '.herdline-chat', 'claude')


def pane_of(env):
    """Where the request is filed: the Herdr pane, else the core terminal."""
    if env.get('HERDR_ENV') == '1' and env.get('HERDR_PANE_ID'):
        return env['HERDR_PANE_ID']
    terminal = env.get('HC_TERMINAL_ID')
    return 'core:' + terminal if terminal else None


def pane_key(pane):
    return re.sub(r'[^A-Za-z0-9_-]', '_', pane)[:64]


def attached(folder, now):
    try:
        return now - os.stat(os.path.join(folder, 'attached')).st_mtime <= ATTACH_TTL
    except OSError:
        return False


def clip(value, limit=MAX_DETAIL):
    return value[:limit] if isinstance(value, str) else ''


def summary(tool, tool_input):
    """The one thing a person decides on, as plain text."""
    if not isinstance(tool_input, dict):
        return ''
    if tool == 'ExitPlanMode':
        return clip(tool_input.get('plan'))
    for key in ('command', 'file_path', 'notebook_path', 'url', 'pattern', 'path', 'query', 'description'):
        if isinstance(tool_input.get(key), str) and tool_input[key]:
            text = tool_input[key]
            if key == 'command' and isinstance(tool_input.get('description'), str) and tool_input['description']:
                text = tool_input['description'] + '\n' + text
            return clip(text)
    return clip(json.dumps(tool_input, ensure_ascii=False, separators=(',', ':')))


def questions_of(tool_input):
    asked = tool_input.get('questions') if isinstance(tool_input, dict) else None
    if not isinstance(asked, list) or not 0 < len(asked) <= MAX_QUESTIONS:
        return None
    out = []
    for q in asked:
        if not isinstance(q, dict) or not isinstance(q.get('question'), str) or not q['question']:
            return None
        options = q.get('options')
        if not isinstance(options, list) or not all(isinstance(o, dict) and isinstance(o.get('label'), str) for o in options):
            return None
        out.append({
            'question': clip(q['question'], 1000),
            'header': clip(q.get('header'), 100),
            'multiSelect': q.get('multiSelect') is True,
            'options': [{'label': clip(o['label'], 200), 'description': clip(o.get('description'), 500)} for o in options],
        })
    return out


def request_of(event, env, now):
    """The request to publish and what to remember, or None when this hook
    does not handle the event."""
    name, tool = event.get('hook_event_name'), event.get('tool_name')
    tool_input = event.get('tool_input')
    base = {
        'v': 1,
        'pane': pane_of(env),
        'session_id': clip(event.get('session_id'), 200),
        'cwd': clip(event.get('cwd'), 1000),
        'tool_name': clip(tool, 200),
        'event': name,
        'created': now,
        'hook_pid': os.getpid(),
    }
    if name == 'PermissionRequest' and isinstance(tool, str):
        if tool == 'AskUserQuestion':
            return None  # asked through PreToolUse, which can answer it
        suggestions = event.get('permission_suggestions')
        suggestions = suggestions if isinstance(suggestions, list) else []
        options = ['once', 'reject']
        if suggestions and tool != 'ExitPlanMode':
            options.insert(1, 'always')
        base.update(id='per_' + secrets.token_hex(12), kind='permission', detail=summary(tool, tool_input), options=options)
        return base, {'suggestions': suggestions}
    if name == 'PreToolUse' and tool == 'AskUserQuestion':
        questions = questions_of(tool_input)
        if questions is None:
            return None
        base.update(id='que_' + secrets.token_hex(12), kind='question', questions=questions)
        return base, {'input': tool_input}
    return None


def write_json(path, value):
    tmp = '%s.%d.tmp' % (path, os.getpid())
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, 'w') as out:
        json.dump(value, out, ensure_ascii=False)
    os.replace(tmp, path)


def read_answer(path):
    try:
        info = os.lstat(path)
        if not stat.S_ISREG(info.st_mode) or info.st_uid != os.geteuid():
            return None
        with open(path) as handle:
            answer = json.load(handle)
        return answer if isinstance(answer, dict) else None
    except (OSError, ValueError):
        return None


def output(event_name, request, kept, answer):
    """Claude's decision for the app's answer, or None when it is not one."""
    if request['kind'] == 'permission':
        decision = answer.get('decision')
        if decision not in request['options']:
            return None
        if decision == 'reject':
            body = {'behavior': 'deny', 'message': 'Rejected from Herdline.'}
        else:
            body = {'behavior': 'allow'}
            if decision == 'always':
                body['updatedPermissions'] = kept['suggestions']
        return {'hookSpecificOutput': {'hookEventName': 'PermissionRequest', 'decision': body}}
    if answer.get('cancel') is True:
        return {'hookSpecificOutput': {'hookEventName': 'PreToolUse', 'permissionDecision': 'deny',
                                       'permissionDecisionReason': 'Declined from Herdline.'}}
    given = answer.get('answers')
    if not isinstance(given, dict):
        return None
    answers = {}
    for index, question in enumerate(request['questions']):
        labels = given.get('q%d' % index)
        labels = [labels] if isinstance(labels, str) else labels
        if not isinstance(labels, list) or not labels or not all(isinstance(l, str) and l for l in labels):
            return None
        if not question['multiSelect'] and len(labels) != 1:
            return None
        answers[question['question']] = ', '.join(labels)
    updated = dict(kept['input'])
    updated['answers'] = answers
    return {'hookSpecificOutput': {'hookEventName': 'PreToolUse', 'permissionDecision': 'allow',
                                   'permissionDecisionReason': 'Answered from Herdline.', 'updatedInput': updated}}


def run(event, env, wait=WAIT, clock=time.time, sleep=time.sleep):
    """The hook's stdout object, or None to leave the decision to Claude."""
    pane = pane_of(env)
    if pane is None or not isinstance(event, dict):
        return None
    folder = os.path.join(root(env), 'panes', pane_key(pane))
    if not attached(folder, clock()):
        return None
    made = request_of(event, env, clock())
    if made is None:
        return None
    request, kept = made
    request['expires'] = request['created'] + wait
    path = os.path.join(folder, request['id'] + '.json')
    answer_path = os.path.join(folder, request['id'] + '.answer.json')
    write_json(path, request)
    try:
        deadline = clock() + wait
        while clock() < deadline and attached(folder, clock()):
            answer = read_answer(answer_path)
            if answer is not None:
                result = output(event.get('hook_event_name'), request, kept, answer)
                if result is not None:
                    return result
                # Not an answer to this request: forget it and keep waiting.
                try:
                    os.unlink(answer_path)
                except OSError:
                    pass
            sleep(POLL)
        return None
    finally:
        for leftover in (path, answer_path):
            try:
                os.unlink(leftover)
            except OSError:
                pass


def main():
    try:
        result = run(json.load(sys.stdin), os.environ)
    except Exception:
        result = None
    if result is not None:
        sys.stdout.write(json.dumps(result, ensure_ascii=False))
        sys.stdout.flush()
    return 0


if __name__ == '__main__':
    sys.exit(main())
