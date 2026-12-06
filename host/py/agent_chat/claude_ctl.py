# Claude Code control over SSH exec, for dialogs the Herdline hook
# (host/claude/herdline-claude-hook.py) published. Run as
#   python3 - <op> <pane> <payload>
# after the host gate proved the pane's agent. Nothing here talks to Claude:
# the hook holds the request open and takes the answer file written here.
# Ops: dialogs, submit, cancel. One reply line: a word, a tab and a JSON
# payload, in the words `opencode_ctl.py` speaks (dialogs, dialogs_more,
# submitted, cancelled, not_open, answered, invalid).
import json
import os
import re
import sys
import time

MAX_DIALOGS = 5
MAX_DETAIL = 4000
MAX_DIALOG = 12000
LABELS = {'once': 'Allow once', 'always': 'Always allow', 'reject': 'Reject'}
PLAN_LABELS = {'once': 'Approve plan', 'reject': 'Reject'}


def text(value):
    return value if isinstance(value, str) else ''


def spans(value, extra=''):
    out = [{'text': text(value)[:MAX_DETAIL]}] if text(value) else []
    if text(extra):
        out.append({'text': ' — ' + text(extra)[:MAX_DETAIL], 'style': 'em'})
    return out


def alive(pid):
    if not isinstance(pid, int) or pid <= 0:
        return False
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except OSError:
        pass
    return True


def requests(folder, now):
    """The pane's open requests, oldest first. A request whose hook is gone
    or past its expiry is dropped, never listed."""
    found = []
    try:
        names = os.listdir(folder)
    except OSError:
        return found
    for name in names:
        if not name.endswith('.json') or name.endswith('.answer.json') or name.endswith('.tmp'):
            continue
        path = os.path.join(folder, name)
        try:
            with open(path) as handle:
                entry = json.load(handle)
        except (OSError, ValueError):
            continue
        ok = (isinstance(entry, dict) and entry.get('id') == name[:-5] and re.fullmatch(r'(per|que)_[0-9a-f]{24}', entry['id'])
              and entry.get('kind') in ('permission', 'question'))
        if not ok:
            continue
        if not alive(entry.get('hook_pid')) or now > entry.get('expires', 0):
            for stale in (path, path[:-5] + '.answer.json'):
                try:
                    os.unlink(stale)
                except OSError:
                    pass
            continue
        found.append(entry)
    found.sort(key=lambda e: (e.get('created', 0), e['id']))
    return found


def dialog(entry):
    if entry['kind'] == 'permission':
        labels = PLAN_LABELS if entry.get('tool_name') == 'ExitPlanMode' else LABELS
        blocks = []
        if text(entry.get('detail')):
            blocks.append({'kind': 'pre', 'text': entry['detail'][:MAX_DETAIL]})
        blocks.append({'kind': 'field', 'field': {'name': 'decision'}})
        field = {
            'kind': 'choice', 'name': 'decision', 'label': [], 'required': True,
            'options': [{'value': value, 'label': [{'text': labels[value]}]} for value in entry['options'] if value in labels],
        }
        return {'dialogId': entry['id'], 'kind': 'permission', 'title': text(entry.get('tool_name'))[:200], 'submittable': True,
                'form': {'sections': [{'title': [], 'blocks': blocks}], 'fields': [field], 'hidden': []}}
    fields, blocks = [], []
    asked = entry.get('questions') if isinstance(entry.get('questions'), list) else []
    for index, question in enumerate(asked):
        field = {
            'kind': 'choice', 'name': 'q%d' % index, 'label': spans(question.get('header')), 'required': True,
            'multi': question.get('multiSelect') is True, 'other': True,
            'options': [{'value': o['label'], 'label': spans(o['label'], o.get('description')), 'checked': False} for o in question.get('options', [])],
        }
        if text(question.get('question')):
            field['help'] = spans(question['question'])
        fields.append(field)
        blocks.append({'kind': 'field', 'field': {'name': field['name']}})
    whole = {'dialogId': entry['id'], 'kind': 'form', 'title': text(asked[0].get('header') if asked else '')[:200],
             'submittable': True, 'cancellable': True,
             'form': {'sections': [{'title': [], 'blocks': blocks}], 'fields': fields, 'hidden': []}}
    if not fields or len(json.dumps(whole, separators=(',', ':'))) > MAX_DIALOG:
        whole.update(submittable=False, form=None, unsupported={'reason': 'size', 'subject': ''})
        del whole['form']
    return whole


def valid_answer(entry, payload):
    """The answer file's body for the phone's reply, or None when it is not
    one this request takes."""
    if entry['kind'] == 'permission':
        decision = payload.get('decision')
        return {'decision': decision} if decision in entry['options'] else None
    data = payload.get('answer')
    asked = entry.get('questions') or []
    if not isinstance(data, dict) or set(data) - {'q%d' % i for i in range(len(asked))}:
        return None
    answers = {}
    for index, question in enumerate(asked):
        value = data.get('q%d' % index)
        labels = [value] if isinstance(value, str) else value
        if not isinstance(labels, list) or not labels or not all(isinstance(l, str) and l for l in labels):
            return None
        if question.get('multiSelect') is not True and len(labels) != 1:
            return None
        answers['q%d' % index] = labels
    return {'answers': answers}


def write_once(path, body):
    """Writes the answer unless one is there; False when one is."""
    tmp = '%s.%d.tmp' % (path, os.getpid())
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    try:
        with os.fdopen(fd, 'w') as out:
            json.dump(body, out)
        try:
            os.link(tmp, path)
        except FileExistsError:
            return False
        return True
    finally:
        os.unlink(tmp)


def main(argv, home, now):
    op, pane = argv[0], argv[1]
    payload = json.loads(argv[2]) if len(argv) > 2 and argv[2] else {}
    base = os.path.join(home, '.herdline-chat', 'claude')
    os.makedirs(base, mode=0o700, exist_ok=True)
    folder = os.path.join(base, 'panes', re.sub(r'[^A-Za-z0-9_-]', '_', pane)[:64])
    os.makedirs(folder, mode=0o700, exist_ok=True)
    # The hook only waits while a phone has read this pane's dialogs lately.
    marker = os.path.join(folder, 'attached')
    with open(marker, 'a'):
        pass
    os.utime(marker, (now, now))
    found = requests(folder, now)
    if op == 'dialogs':
        word = 'dialogs_more' if len(found) > MAX_DIALOGS else 'dialogs'
        return word + '\t' + json.dumps([dialog(e) for e in found[:MAX_DIALOGS]], separators=(',', ':'))
    entry = next((e for e in found if e['id'] == payload.get('dialogId')), None)
    if entry is None:
        return 'not_open\tnull'
    answer_path = os.path.join(folder, entry['id'] + '.answer.json')
    if os.path.exists(answer_path):
        return 'answered\tnull'
    if op == 'submit':
        body = valid_answer(entry, payload)
        if body is None:
            return 'invalid\tnull'
        return ('submitted' if write_once(answer_path, body) else 'answered') + '\tnull'
    if op == 'cancel' and entry['kind'] == 'question':
        return ('cancelled' if write_once(answer_path, {'cancel': True}) else 'answered') + '\tnull'
    return 'invalid\tnull'


if __name__ == '__main__':
    print(main(sys.argv[1:], os.environ.get('HOME') or os.path.expanduser('~'), time.time()))
