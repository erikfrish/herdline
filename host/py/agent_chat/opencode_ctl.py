"""One call to a discovered, already-running local OpenCode or Kilo server.

argv: flavor (opencode | kilo), op (send | state | status | withdraw |
promote | dialogs | submit | abort | children | models | set_model |
set_thinking | context), session id, payload JSON (`-`: the payload is the
first line of fd 3, so a long message never rides in the command line,
which Linux caps at 128 KiB an argument), and `media` for an OpenCode send
with staged files: then opencode_media.py is part of this script and
{records, target} come on fd 3 (after the payload line); prepare() turns
them into the prompt's files or a MediaRefusal ('media\t<code>') before
anything is sent. Prints one line: a word, or a word, a tab and a JSON
payload. Kilo
takes only dialogs, submit, abort and the four model ops; the rest are
OpenCode's own inbox (Kilo's send is kilo_ctl.py).

Discovery reads only this user's default state directories under $HOME,
never another process's environment:
- OpenCode: exactly one $HOME/.local/state/opencode/service*.json.
- Kilo: $HOME/.local/state/kilo/daemon.json, or its fallback
  $HOME/.local/share/kilo/state/daemon.json (kilo core/src/global.ts:25-26,
  kilocode/daemon/daemon.ts:97-99); exactly one of them may exist.
A server registered elsewhere (a custom XDG_STATE_HOME) is not found, and a
bare TUI registers nothing: its worker has no port (kilo cli/cmd/tui.ts:
435-450). Both answer 'no_server'.

The registered server must also be the pane's own: its pid is the pane's
root process or runs under it (HERDLINE_PANE_ROOT:
Herdr's shell_pid from the same pane report the native gate has just
verified the instance against). Only pid ancestry is read (/proc/<pid>/stat
or ps), never another process's environment or command line. Kilo's daemon
started in the pane beside its TUI is the TUI's sibling under that shell,
and the pane's own. A server of another pane on the
same data root, such as a `serve --service` next to an `opencode
--standalone` whose own server listens on stdio only, answers 'no_server'
before any request: nothing is asked of a server outside the pane, for any
op. Alive and in the pane is asked again just before the one request that
changes anything, else 'no_server' and nothing is sent.

Routes, pinned to source:
- OpenCode, anomalyco/opencode fedc6f2 packages/protocol/src/groups:
  GET /api/session/:id (session.ts:234); POST /api/session/:id/prompt
  {id, text, delivery?, files?} -> {data: Inbox.User} (session.ts:339;
  files are PromptInput {uri, name?, source?}, schema/prompt-input.ts:9-18);
  GET /api/session?parentID=&limit= -> {data: [Session.Info], cursor:
  {previous?, next?}} (session.ts:114-120, :128-145), then ?cursor=&limit=
  with the opaque cursor.next only: it carries the filters (core/src/
  session.ts:125-131) and is made for every non-empty page, the last one
  too (:403-427), so only an empty page ends the list;
  GET /api/session/active -> {data: {id: {type}}}, absent = inactive
  (session.ts:222); GET /api/session/:id/inbox -> {data: [Inbox.Info]} in
  enqueue order (session.ts:542); DELETE /api/session/:id/inbox/:inboxID,
  a no-op once unavailable (session.ts:556); PATCH .../inbox/:inboxID
  {delivery} (session.ts:569); GET /api/session/:id/message/:messageID
  (session.ts:709); GET /api/session/:id/permission (permission.ts:114);
  POST /api/session/:id/permission/:requestID/reply {decision}
  (permission.ts:142); POST /api/session/:id/interrupt -> {interrupted}
  (session.ts:676).
  Model, effort and context: GET /api/model?location[directory]= ->
  {data: [Model.Info {id, providerID, name, capabilities, variants: [{id}],
  limit: {context}, enabled}]} (model.ts), GET /api/model/default, the
  session's own `model` (Model.Ref {id, providerID, variant?}) and
  `revert`, POST /api/session/:id/model {model: Model.Ref} -> 204
  (session.ts, session.switchModel: the next provider turn; the effort is
  the ref's variant, absent or 'default' is none), GET /api/session/:id/
  message?type=assistant&order=desc&limit= for the last turn's `tokens`
  {input, output, reasoning, cache {read, write}} (session-message.ts).
  The context used is those five summed over the model's limit.context, as
  the TUI's contextUsage does (tui/src/util/session.ts).
- Kilo, packages/opencode/src/server/routes/instance/httpapi/groups:
  GET /session/:id (session.ts SessionPaths.get); GET /permission?directory=
  (permission.ts:36); POST /permission/:requestID/reply?directory=
  {reply, interactive} (permission.ts:44); POST /session/:id/abort ->
  boolean (session.ts:285). Session routes resolve the session's own
  directory; the permission routes take it from the session as read.
  GET /config/providers?directory= -> {providers: [{id, models: {id: Model
  {providerID, name, capabilities, limit: {context}, variants: {name: ...}}}}]}
  (config.ts), the session's own `model` {id, providerID, variant}, and GET
  /session/:id/message?directory=&limit= -> [{info: Assistant {tokens, role,
  providerID, modelID}, parts}]. Kilo has no route that switches a session's
  model (session.ts PATCH takes title, metadata, permission, time only): a
  choice made here is kept per session in $HOME/.local/state/herdline/
  kilo-model/<session>.json and kilo_ctl.py sends it as the next prompt's
  model and variant, which Kilo then saves on the session (prompt.ts
  PromptInput, setAgentModel). It holds only while the server's own model
  is still the one it was chosen over.
"""
import base64
import glob
import json
import os
import stat
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request

flavor, op, session, payload = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
# A send whose staged files come on fd 3; opencode_media.py is then
# prepended to this script by the native caller.
MEDIA = sys.argv[5:] == ['media']
LIMIT = 65536
GIVEN = os.fdopen(3, 'rb') if payload == '-' else None
if GIVEN is not None:
    payload = GIVEN.readline().decode('utf-8')
# Five full requests stay well inside the 64 KiB reply the host reads.
MAX_DIALOGS = 5
MAX_DETAIL = 4000
DECISIONS = (('once', 'Allow once'), ('always', 'Always allow'), ('reject', 'Reject'))
DELIVERIES = ('steer', 'queue')
# Shown in the queue panel only; a withdraw restores the app's own record.
MAX_QUEUED = 20
MAX_QUEUED_TEXT = 2000
# Children shown by title; one more read says whether there are others.
MAX_CHILDREN = 50
MAX_CHILD_TITLE = 200
# Small pages keep each reply far inside LIMIT.
CHILD_PAGE = 10
KILO_OPS = ('dialogs', 'submit', 'cancel', 'abort', 'models', 'set_model', 'set_thinking', 'context', 'events')
# Model lists and message pages are far larger than any reply: read whole
# with this cap, then cut to what one reply holds.
BIG = 8 * 1024 * 1024
# What the models reply may weigh, well inside the 64 KiB the host reads.
MODELS_FIT = 48000
MAX_MODEL_TEXT = 160
MAX_VARIANTS = 16
# Assistant messages carry their content: a few are read, the newest with
# usage is the meter's.
MESSAGE_PAGE = 4
NO_EFFORT = 'default'
# The session as the server knows it, read by verified().
info = {}
# One form or question set per dialog: five stay inside the 64 KiB reply.
MAX_DIALOG = 12000
MAX_FIELDS = 50
MAX_OPTIONS = 100
# The text formats a phone keyboard and the app's checks know.
FORMATS = {None: 'text', 'email': 'email', 'uri': 'url', 'date': 'date', 'date-time': 'datetime-local'}


class NoServer(Exception):
    pass


class Refused(Exception):
    pass


class BoundRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, target):
        return None


transport = urllib.request.build_opener(urllib.request.ProxyHandler({}), BoundRedirect())


def registration():
    home = os.path.realpath(os.environ['HOME'])
    if flavor == 'opencode':
        root = os.path.join(home, '.local', 'state', 'opencode')
        if os.path.realpath(root) != root:
            raise Refused()
        files = glob.glob(os.path.join(root, 'service*.json'))
    else:
        files = []
        for root in (os.path.join(home, '.local', 'state', 'kilo'), os.path.join(home, '.local', 'share', 'kilo', 'state')):
            file = os.path.join(root, 'daemon.json')
            if os.path.lexists(file):
                if os.path.realpath(root) != root:
                    raise Refused()
                files.append(file)
    if not files:
        raise NoServer()
    if len(files) != 1:
        raise Refused()
    file = files[0]
    info = os.lstat(file)
    if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or stat.S_IMODE(info.st_mode) != 0o600 or info.st_size > LIMIT:
        raise Refused()
    with open(file) as handle:
        data = json.load(handle)
    url = data['url']
    address = urllib.parse.urlsplit(url)
    if address.scheme != 'http' or address.hostname not in ('127.0.0.1', 'localhost', '::1') or address.username or address.password or address.path not in ('', '/') or address.query or address.fragment:
        raise Refused()
    pid = data.get('pid')
    if not isinstance(pid, int) or isinstance(pid, bool) or pid <= 0:
        raise Refused()
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        # A registration its server outlived: nothing is listening for it.
        raise NoServer()
    if not in_pane(pid):
        # Another pane's server on the same data root: never this pane's.
        raise NoServer()
    headers = {'Content-Type': 'application/json'}
    if flavor == 'opencode':
        if data.get('password'):
            headers['Authorization'] = 'Basic ' + base64.b64encode(('opencode:' + data['password']).encode()).decode()
    else:
        user, password = data['username'], data['password']
        if not isinstance(user, str) or not isinstance(password, str):
            raise Refused()
        headers['Authorization'] = 'Basic ' + base64.b64encode((user + ':' + password).encode()).decode()
    return url.rstrip('/'), headers, pid


def in_pane(pid):
    """Whether `pid` runs in the pane's process tree: the root itself (a
    server exec'd as the pane's command) or anything under it.

    Ancestry is all it reads, so a herdr or tmux nested in this pane, whose
    inner panes' processes all sit under this root, gives an inner pane's
    server as this pane's own. Told apart only by which process listens on
    the registered port, which is not read here (another process's
    sockets). The other way holds: from an inner pane, the outer pane's
    server is not under the inner root and is never asked."""
    try:
        root = int(os.environ.get('HERDLINE_PANE_ROOT', ''))
    except ValueError:
        return False
    if root <= 1:
        return False
    if pid == root:
        return True
    for _ in range(64):
        pid = parent(pid)
        if pid == root:
            return True
        if pid is None or pid <= 1:
            return False
    return False


def ours(pid):
    """The registered server, still alive and still in the pane's tree."""
    try:
        os.kill(pid, 0)
    except OSError:
        return False
    return in_pane(pid)


def parent(pid):
    """`pid`'s parent: /proc on Linux, else `ps`; None when unreadable."""
    try:
        with open('/proc/%d/stat' % pid) as handle:
            return int(handle.read().rsplit(')', 1)[1].split()[1])
    except (OSError, ValueError, IndexError):
        pass
    try:
        found = subprocess.run(['ps', '-o', 'ppid=', '-p', str(pid)], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=5)
        return int(found.stdout.strip())
    except (OSError, ValueError, subprocess.SubprocessError):
        return None


def call(base, headers, method, path, body=None, timeout=10, limit=LIMIT):
    data = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    with transport.open(request, timeout=timeout) as response:
        raw = response.read(limit + 1)
    if len(raw) > limit:
        raise ValueError('too large')
    return json.loads(raw) if raw.strip() else None


def quoted(value):
    return urllib.parse.quote(value, safe='')


def verified(base, headers):
    """The session as the server knows it: its directory for Kilo, '' for
    OpenCode. Before any change is asked, so every failure is a refusal."""
    global info
    if flavor == 'opencode':
        found = call(base, headers, 'GET', '/api/session/' + quoted(session))['data']
        if found['id'] != session:
            raise Refused()
        info = found
        return ''
    found = call(base, headers, 'GET', '/session/' + quoted(session))
    directory = found['directory']
    if found['id'] != session or not isinstance(directory, str) or not os.path.isabs(directory):
        raise Refused()
    info = found
    return directory


def open_requests(base, headers, directory):
    if flavor == 'opencode':
        found = call(base, headers, 'GET', '/api/session/' + quoted(session) + '/permission')['data']
    else:
        found = call(base, headers, 'GET', '/permission?directory=' + quoted(directory))
    if not isinstance(found, list):
        raise ValueError('not a list')
    return [entry for entry in found if isinstance(entry, dict) and entry.get('sessionID') == session and isinstance(entry.get('id'), str) and entry['id'].startswith('per')]


def text(value):
    return value if isinstance(value, str) else ''


def dialog(entry):
    if flavor == 'opencode':
        title, items = text(entry.get('action')), entry.get('resources')
    else:
        title, items = text(entry.get('permission')), entry.get('patterns')
    blocks = []
    message = text(entry.get('message'))
    if message:
        blocks.append({'kind': 'text', 'spans': [{'text': message[:MAX_DETAIL]}]})
    items = [item for item in items if isinstance(item, str)] if isinstance(items, list) else []
    if items:
        blocks.append({'kind': 'pre', 'text': '\n'.join(items)[:MAX_DETAIL]})
    blocks.append({'kind': 'field', 'field': {'name': 'decision'}})
    field = {
        'kind': 'choice',
        'name': 'decision',
        'label': [],
        'required': True,
        'options': [{'value': value, 'label': [{'text': label}]} for value, label in DECISIONS],
    }
    return {
        'dialogId': entry['id'],
        'kind': 'permission',
        'title': title[:200],
        'submittable': True,
        'form': {'sections': [{'title': [], 'blocks': blocks}], 'fields': [field], 'hidden': []},
    }


def forms(base, headers):
    """OpenCode's pending forms of this session (session.ts:722). The
    `global` owner (MCP elicitation) is no session's: never shown here."""
    found = call(base, headers, 'GET', '/api/session/' + quoted(session) + '/form')['data']
    if not isinstance(found, list):
        raise ValueError('not a list')
    return [entry for entry in found if isinstance(entry, dict) and entry.get('sessionID') == session and isinstance(entry.get('id'), str) and entry['id'].startswith('frm_')]


def form_detail(base, headers, form_id):
    """The form and its state (session.ts:753), or None when the server has none."""
    try:
        found = call(base, headers, 'GET', '/api/session/' + quoted(session) + '/form/' + quoted(form_id))['data']
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        raise
    if not isinstance(found, dict) or found.get('id') != form_id or found.get('sessionID') != session:
        raise ValueError('another form')
    return found


def settled(detail):
    """A word for a form no longer pending, else None."""
    if detail is None:
        return 'not_open'
    status = (detail.get('state') or {}).get('status')
    if status == 'pending':
        return None
    return {'answered': 'answered', 'cancelled': 'not_open'}.get(status, 'not_open')


def questions(base, headers, directory):
    """Kilo's pending questions of this session (groups/question.ts list:
    every session's, so filtered here)."""
    found = call(base, headers, 'GET', '/question?directory=' + quoted(directory))
    if not isinstance(found, list):
        raise ValueError('not a list')
    return [entry for entry in found if isinstance(entry, dict) and entry.get('sessionID') == session and isinstance(entry.get('id'), str) and entry['id'].startswith('que')]


class Unsupported(Exception):
    """A form Chat can't show whole: said in words, never a subset."""
    def __init__(self, reason, subject=''):
        super().__init__(reason)
        self.reason, self.subject = reason, subject[:120]


def spans(value, extra=''):
    out = [{'text': text(value)[:MAX_DETAIL]}] if text(value) else []
    if text(extra):
        out.append({'text': ' — ' + text(extra)[:MAX_DETAIL], 'style': 'em'})
    return out


def options_of(field, checked):
    options = field.get('options')
    if not isinstance(options, list) or len(options) > MAX_OPTIONS or not all(isinstance(o, dict) and isinstance(o.get('value'), str) for o in options):
        raise Unsupported('field', text(field.get('title')) or text(field.get('key')))
    return [{'value': o['value'], 'label': spans(o.get('label') or o['value'], o.get('description')), 'checked': o['value'] in checked} for o in options]


def form_field(field):
    """One OpenCode field as the app's field (schema/form.ts:43-114)."""
    kind, key = field.get('type'), field['key']
    name = text(field.get('title')) or key
    out = {'name': key, 'label': spans(name), 'required': field.get('required') is True}
    if text(field.get('description')):
        out['help'] = spans(field['description'])
    default = field.get('default')
    if kind == 'string' and 'options' in field:
        out.update(kind='choice', other=field.get('custom') is True, options=options_of(field, [default]))
    elif kind == 'string':
        if field.get('format') not in FORMATS:
            raise Unsupported('field', name)
        out.update(kind='text', type=FORMATS[field.get('format')], value=text(default), placeholder=text(field.get('placeholder')))
        for limit in ('minLength', 'maxLength'):
            if isinstance(field.get(limit), int):
                out[limit] = field[limit]
        if text(field.get('pattern')):
            out['pattern'] = field['pattern']
    elif kind in ('number', 'integer'):
        number = default if isinstance(default, (int, float)) and not isinstance(default, bool) else None
        out.update(kind='text', type=kind, value='' if number is None else json.dumps(number), placeholder='')
        for limit, to in (('minimum', 'min'), ('maximum', 'max')):
            if isinstance(field.get(limit), (int, float)) and not isinstance(field.get(limit), bool):
                out[to] = field[limit]
    elif kind == 'boolean':
        checked = [json.dumps(default)] if isinstance(default, bool) else []
        out.update(kind='choice', other=False, options=[
            {'value': 'true', 'label': [{'text': 'Yes'}], 'checked': 'true' in checked},
            {'value': 'false', 'label': [{'text': 'No'}], 'checked': 'false' in checked},
        ])
    elif kind == 'multiselect':
        out.update(kind='choice', multi=True, other=field.get('custom') is True,
                   options=options_of(field, default if isinstance(default, list) else []))
        for limit in ('minItems', 'maxItems'):
            if isinstance(field.get(limit), int):
                out[limit] = field[limit]
    else:
        raise Unsupported('field', name)
    return out


def form_dialog(entry):
    """An OpenCode form as the app's form, whole or refused in words."""
    dialog = {'dialogId': entry['id'], 'kind': 'form', 'title': text(entry.get('title'))[:200], 'submittable': False, 'cancellable': True}
    try:
        fields, blocks, kinds = entry.get('fields'), [], {}
        if not isinstance(fields, list) or not 0 < len(fields) <= MAX_FIELDS or not all(isinstance(f, dict) and isinstance(f.get('key'), str) for f in fields):
            raise Unsupported('size')
        shown = []
        for field in fields:
            key, kind = field['key'], field.get('type')
            name = text(field.get('title')) or key
            when = field.get('when') or []
            # A condition on a field Chat does not answer (hidden, a link, a
            # later or unknown one) can't be checked on the phone.
            if not isinstance(when, list) or any(not isinstance(c, dict) or kinds.get(c.get('key')) not in ('answered',) or c.get('op') not in ('eq', 'neq') for c in when):
                raise Unsupported('condition', name)
            if kind == 'external':
                url = text(field.get('url'))
                if urllib.parse.urlsplit(url).scheme not in ('http', 'https'):
                    raise Unsupported('link', name)
                kinds[key] = 'external'
                blocks.append({'kind': 'link', 'url': url, 'label': spans(name, field.get('description'))})
                continue
            if field.get('hidden') is True:
                # Skips the prompt: the server takes its default (form.ts:47-49).
                kinds[key] = 'hidden'
                continue
            mapped = form_field(field)
            if when:
                mapped['when'] = [{'key': c['key'], 'op': c['op'], 'value': c.get('value')} for c in when]
            kinds[key] = 'answered'
            shown.append(mapped)
            blocks.append({'kind': 'field', 'field': {'name': key}})
        form = {'sections': [{'title': [], 'blocks': blocks}], 'fields': shown, 'hidden': []}
        whole = dict(dialog, submittable=True, form=form)
        if len(json.dumps(whole, separators=(',', ':'))) > MAX_DIALOG:
            raise Unsupported('size')
        return whole
    except Unsupported as why:
        return dict(dialog, unsupported={'reason': why.reason, 'subject': why.subject})


def question_dialog(entry):
    """A Kilo question set as one form: field qN per question, its option
    labels as values, since a reply names labels (schema/v1/question.ts)."""
    dialog = {'dialogId': entry['id'], 'kind': 'form', 'title': '', 'submittable': False, 'cancellable': True}
    asked = entry.get('questions')
    try:
        if not isinstance(asked, list) or not 0 < len(asked) <= MAX_FIELDS or not all(isinstance(q, dict) for q in asked):
            raise Unsupported('size')
        fields, blocks = [], []
        for index, question in enumerate(asked):
            options = question.get('options')
            if not isinstance(options, list) or len(options) > MAX_OPTIONS or not all(isinstance(o, dict) and isinstance(o.get('label'), str) for o in options):
                raise Unsupported('field', text(question.get('header')))
            multi = question.get('multiple') is True
            # The default is a label, for one-choice questions only.
            default = question.get('default') if not multi else None
            field = {
                'kind': 'choice', 'name': 'q%d' % index, 'label': spans(question.get('header')), 'required': True,
                'multi': multi, 'other': question.get('custom') is not False,
                'options': [{'value': o['label'], 'label': spans(o['label'], o.get('description')), 'checked': o['label'] == default} for o in options],
            }
            if text(question.get('question')):
                field['help'] = spans(question['question'])
            fields.append(field)
            blocks.append({'kind': 'field', 'field': {'name': field['name']}})
        whole = dict(dialog, title=text(asked[0].get('header'))[:200], submittable=True,
                     form={'sections': [{'title': [], 'blocks': blocks}], 'fields': fields, 'hidden': []})
        if len(json.dumps(whole, separators=(',', ':'))) > MAX_DIALOG:
            raise Unsupported('size')
        return whole
    except Unsupported as why:
        return dict(dialog, unsupported={'reason': why.reason, 'subject': why.subject})


class Invalid(Exception):
    pass


def holds(condition, answers):
    """schema/form.ts:28-41: unanswered is false for eq and neq alike;
    against a multiselect, eq is "includes"."""
    if condition['key'] not in answers:
        return False
    value, wanted = answers[condition['key']], condition.get('value')
    if isinstance(value, list):
        if not isinstance(wanted, str):
            return False
        hit = wanted in value
    elif number(value) and number(wanted) or type(value) is type(wanted):
        hit = value == wanted
    else:
        # A value not of the field's type matches neither way.
        return False
    return hit if condition['op'] == 'eq' else not hit


def number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def coerced(field, value):
    """The phone's value as the field's type, else Invalid; None is no answer."""
    kind = field.get('type')
    if value is None or value == '' or value == []:
        return None
    if kind == 'string':
        if not isinstance(value, str):
            raise Invalid()
        if 'options' in field and field.get('custom') is not True and value not in [o.get('value') for o in field['options']]:
            raise Invalid()
        return value
    if kind in ('number', 'integer'):
        try:
            number = float(value) if isinstance(value, str) else value
        except ValueError:
            raise Invalid()
        if isinstance(number, bool) or not isinstance(number, (int, float)) or number != number or number in (float('inf'), float('-inf')):
            raise Invalid()
        if kind == 'integer':
            if number != int(number):
                raise Invalid()
            return int(number)
        return number
    if kind == 'boolean':
        if value in (True, 'true'):
            return True
        if value in (False, 'false'):
            return False
        raise Invalid()
    if kind == 'multiselect':
        values = [value] if isinstance(value, str) else value
        if not isinstance(values, list) or not all(isinstance(v, str) for v in values):
            raise Invalid()
        known = [o.get('value') for o in field.get('options') or []]
        if field.get('custom') is not True and any(v not in known for v in values):
            raise Invalid()
        return values
    raise Invalid()


def form_answer(detail, data):
    """The answer the server takes, re-checked against its own fields: only
    active, answerable keys; a required active one must be answered."""
    if not isinstance(data, dict):
        raise Invalid()
    fields = detail.get('fields') if isinstance(detail.get('fields'), list) else []
    answerable = {f.get('key') for f in fields if isinstance(f, dict) and f.get('type') != 'external' and f.get('hidden') is not True}
    if any(key not in answerable for key in data):
        raise Invalid()
    answers = {}
    for field in fields:
        key = field.get('key')
        if key not in answerable or not all(holds(c, answers) for c in field.get('when') or []):
            continue
        value = coerced(field, data.get(key))
        if value is None:
            if field.get('required') is True:
                raise Invalid()
            continue
        answers[key] = value
    return answers


def question_answers(entry, data):
    """Label lists in question order (question.ts ReplyPayload)."""
    if not isinstance(data, dict):
        raise Invalid()
    asked = entry.get('questions') or []
    if set(data) - {'q%d' % i for i in range(len(asked))}:
        raise Invalid()
    answers = []
    for index, question in enumerate(asked):
        value = data.get('q%d' % index)
        labels = [value] if isinstance(value, str) else value
        if not isinstance(labels, list) or not labels or not all(isinstance(l, str) and l for l in labels):
            raise Invalid()
        if question.get('multiple') is not True and len(labels) != 1:
            raise Invalid()
        known = [o.get('label') for o in question.get('options') or []]
        if question.get('custom') is False and any(l not in known for l in labels):
            raise Invalid()
        answers.append(labels)
    return answers


def active(base, headers):
    """Whether the server runs this session: protocol groups/session.ts
    SessionActive {type: 'running'} (:43-45), absent = inactive (:222-229).
    Any other shape is unreadable, never taken as idle."""
    found = call(base, headers, 'GET', '/api/session/active')['data']
    if not isinstance(found, dict) or not all(entry == {'type': 'running'} for entry in found.values()):
        raise ValueError('not SessionActive')
    return session in found


def inbox(base, headers):
    found = call(base, headers, 'GET', '/api/session/' + quoted(session) + '/inbox')['data']
    if not isinstance(found, list) or not all(isinstance(entry, dict) and entry.get('sessionID') == session for entry in found):
        raise ValueError('not this session')
    return found


def request_id(inbox_id):
    """The app's request id inside an inbox id it made (msg_<uuid>), else None."""
    if not isinstance(inbox_id, str) or not inbox_id.startswith('msg_'):
        return None
    rest = inbox_id[4:]
    shaped = len(rest) == 36 and all(c == '-' if at in (8, 13, 18, 23) else c in '0123456789abcdef' for at, c in enumerate(rest))
    return rest if shaped else None


def state(base, headers):
    queued = []
    for entry in inbox(base, headers):
        payload = entry.get('payload')
        queue = {'steer': 'steering', 'queue': 'followUp'}.get(entry.get('delivery'))
        if entry.get('type') != 'user' or queue is None or not isinstance(payload, dict):
            continue
        queued.append({'requestId': request_id(entry.get('id')), 'text': text(payload.get('text'))[:MAX_QUEUED_TEXT], 'queue': queue})
    return {'idle': not active(base, headers), 'queued': queued[:MAX_QUEUED]}


def children(base, headers):
    """The sessions this one started, most recently updated first as the
    server orders them, and whether more than MAX_CHILDREN exist. Only the returned
    cursor is followed, never decoded or made here; an entry naming another
    parent, or one seen twice, is no list at all."""
    found, seen = [], set()
    query = 'parentID=' + quoted(session)
    while len(found) <= MAX_CHILDREN:
        want = min(CHILD_PAGE, MAX_CHILDREN + 1 - len(found))
        page = call(base, headers, 'GET', '/api/session?' + query + '&limit=' + str(want))
        data, cursor = page['data'], page['cursor']
        if not isinstance(data, list) or not isinstance(cursor, dict) or len(data) > want:
            raise ValueError('not SessionsResponse')
        if not data:
            return found, False
        for entry in data:
            if not isinstance(entry, dict) or entry.get('parentID') != session:
                raise ValueError('another parent')
            child, title = entry.get('id'), entry.get('title', '')
            if not isinstance(child, str) or not child or child in seen or not isinstance(title, str):
                raise ValueError('not a child')
            seen.add(child)
            found.append({'id': child, 'title': title[:MAX_CHILD_TITLE]})
        following = cursor.get('next')
        if not isinstance(following, str) or not following:
            raise ValueError('a page without its next cursor')
        query = 'cursor=' + quoted(following)
    return found[:MAX_CHILDREN], True


def listed(base, headers, inbox_id):
    return entry_of(base, headers, inbox_id) is not None


def entry_of(base, headers, inbox_id):
    """This session's inbox entry with this id, else None."""
    return next((entry for entry in inbox(base, headers) if entry.get('id') == inbox_id), None)



def in_history(base, headers, message_id):
    """Whether the session's history holds this message; a 404 is no."""
    try:
        found = call(base, headers, 'GET', '/api/session/' + quoted(session) + '/message/' + quoted(message_id))['data']
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return False
        raise
    if not isinstance(found, dict) or found.get('id') != message_id:
        raise ValueError('another message')
    return True


def ref_of(value):
    """(provider, model, variant) of a model reference the server named, else None."""
    if not isinstance(value, dict):
        return None
    provider, model, variant = value.get('providerID'), value.get('id') or value.get('modelID'), value.get('variant')
    if not isinstance(provider, str) or not isinstance(model, str) or not provider or not model:
        return None
    if variant in (None, '', NO_EFFORT) or not isinstance(variant, str):
        variant = None
    return provider, model, variant


def pending_file():
    home = os.path.realpath(os.environ['HOME'])
    return os.path.join(home, '.local', 'state', 'herdline', 'kilo-model', quoted(session) + '.json')


def pending(server):
    """The model chosen on the phone for this Kilo session that no prompt has
    carried yet, as a ref. It holds only while the server's own model is still
    the one it was chosen over; a changed one drops it."""
    path = pending_file()
    try:
        with open(path) as handle:
            data = json.loads(handle.read(LIMIT))
    except (OSError, ValueError):
        return None
    base_ref = list(server) if server else None
    chosen_ref = ref_of(data.get('choice')) if isinstance(data, dict) else None
    if chosen_ref is None or data.get('base') != base_ref:
        try:
            os.unlink(path)
        except OSError:
            pass
        return None
    return chosen_ref


def keep_pending(provider, model, variant, server):
    path = pending_file()
    if (provider, model, variant) == server:
        # The server's own model already: nothing to carry.
        try:
            os.unlink(path)
        except OSError:
            pass
        return
    os.makedirs(os.path.dirname(path), mode=0o700, exist_ok=True)
    temp = path + '.tmp'
    descriptor = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, 'w') as handle:
        json.dump({'choice': {'providerID': provider, 'id': model, 'variant': variant}, 'base': list(server) if server else None}, handle)
    os.replace(temp, path)


def clipped(value):
    return value[:MAX_MODEL_TEXT] if isinstance(value, str) else ''


def location_query():
    where = info.get('location', {}).get('directory') if isinstance(info.get('location'), dict) else None
    return '?location%5Bdirectory%5D=' + quoted(where) if isinstance(where, str) and where else ''


def catalog(base, headers, directory):
    """Every usable chat model of the server, in its order:
    {provider, id, name, contextWindow?, reasoning, variants}."""
    found = []
    if flavor == 'opencode':
        entries = call(base, headers, 'GET', '/api/model' + location_query(), limit=BIG)['data']
        for entry in entries if isinstance(entries, list) else []:
            if isinstance(entry, dict):
                variants = [v.get('id') for v in entry.get('variants') or [] if isinstance(v, dict) and isinstance(v.get('id'), str) and v.get('id') != NO_EFFORT]
                found.append((entry.get('providerID'), entry.get('id'), entry, variants))
    else:
        providers = call(base, headers, 'GET', '/config/providers?directory=' + quoted(directory), limit=BIG)['providers']
        for provider in providers if isinstance(providers, list) else []:
            models = provider.get('models') if isinstance(provider, dict) else None
            for key, entry in (models.items() if isinstance(models, dict) else []):
                if isinstance(entry, dict):
                    variants = [name for name in (entry.get('variants') or {}) if isinstance(name, str) and name != NO_EFFORT]
                    found.append((entry.get('providerID') or provider.get('id'), entry.get('id') or key, entry, variants))
    items = []
    for provider, model, entry, variants in found:
        if not isinstance(provider, str) or not isinstance(model, str) or not provider or not model or entry.get('enabled') is False:
            continue
        item = {'provider': clipped(provider), 'id': clipped(model), 'name': clipped(entry.get('name')) or clipped(model)}
        limit = entry.get('limit')
        window = limit.get('context') if isinstance(limit, dict) else None
        if isinstance(window, (int, float)) and not isinstance(window, bool) and window > 0:
            item['contextWindow'] = int(window)
        capabilities = entry.get('capabilities')
        reasoning = capabilities.get('reasoning') if isinstance(capabilities, dict) else None
        item['reasoning'] = reasoning if isinstance(reasoning, bool) else bool(variants)
        item['variants'] = [clipped(v) for v in variants[:MAX_VARIANTS]]
        items.append(item)
    return items


def current_ref(base, headers):
    """The model the session's next turn uses: the phone's pending choice for
    Kilo, else the session's own, else (OpenCode) the server's default."""
    server = ref_of(info.get('model'))
    if flavor == 'kilo':
        return pending(server) or server
    if server:
        return server
    return ref_of(call(base, headers, 'GET', '/api/model/default' + location_query())['data'])


def models_word(base, headers, directory):
    items = catalog(base, headers, directory)
    now = current_ref(base, headers)
    current = None
    if now:
        current = next((m for m in items if (m['provider'], m['id']) == now[:2]), None) or {'provider': clipped(now[0]), 'id': clipped(now[1]), 'name': clipped(now[1]), 'reasoning': False, 'variants': []}
    levels = [NO_EFFORT] + current['variants'] if current and current['variants'] else []
    # The current model leads, so a cut list never loses it.
    ordered = ([current] if current in items else []) + [m for m in items if m is not current]
    shown, size = [], 0
    for item in ordered:
        size += len(json.dumps(item, separators=(',', ':'))) + 1
        if size > MODELS_FIT:
            break
        shown.append(item)
    reply = {'current': current, 'thinking': (now[2] or NO_EFFORT) if levels else None, 'levels': levels, 'items': shown, 'total': len(items)}
    return ('models_more' if len(shown) < len(items) else 'models') + '\t' + json.dumps(reply, separators=(',', ':'))


def chosen(base, headers, directory):
    """(provider, model, variant) a set_model or set_thinking asks for, checked
    against the server's own list; None when it names no usable one."""
    asked = json.loads(payload)
    known = {(m['provider'], m['id']): m for m in catalog(base, headers, directory)}
    now = current_ref(base, headers)
    if op == 'set_model':
        entry = known.get((asked.get('provider'), asked.get('model')))
        if entry is None:
            return None
        explicit = 'variant' in asked
        level = asked['variant'] if explicit else (now[2] if now else None)
    else:
        entry = known.get(now[:2]) if now else None
        if entry is None:
            return None
        level, explicit = asked.get('level'), True
    if level in (None, NO_EFFORT):
        return entry['provider'], entry['id'], None
    if level in entry['variants']:
        return entry['provider'], entry['id'], level
    # An effort kept over a model change only where that model has it.
    return None if explicit else (entry['provider'], entry['id'], None)


def context_of(base, headers, directory):
    """The last turn's tokens against the model's window, or None while none
    has run: {tokens, contextWindow?, percent?}."""
    if flavor == 'opencode':
        path = '/api/session/' + quoted(session) + '/message?type=assistant&order=desc&limit=%d' % MESSAGE_PAGE
    else:
        path = '/session/' + quoted(session) + '/message?directory=' + quoted(directory) + '&limit=%d' % MESSAGE_PAGE
    found = call(base, headers, 'GET', path, limit=BIG)
    entries = found.get('data') if isinstance(found, dict) else found
    revert = info.get('revert', {}).get('messageID') if isinstance(info.get('revert'), dict) else None
    last = None
    for entry in entries if isinstance(entries, list) else []:
        message = entry.get('info') if isinstance(entry, dict) and isinstance(entry.get('info'), dict) else entry
        if not isinstance(message, dict) or message.get('role', message.get('type')) != 'assistant':
            continue
        identity = message.get('id') if isinstance(message.get('id'), str) else ''
        if isinstance(revert, str) and identity and identity >= revert:
            continue
        tokens = message.get('tokens')
        if not isinstance(tokens, dict):
            continue
        cache = tokens.get('cache') if isinstance(tokens.get('cache'), dict) else {}
        used = sum(int(n) for n in (tokens.get('input'), tokens.get('output'), tokens.get('reasoning'), cache.get('read'), cache.get('write')) if isinstance(n, (int, float)) and not isinstance(n, bool))
        if used > 0 and (last is None or identity > last[0]):
            last = (identity, used, ref_of(message.get('model')) or ref_of({'providerID': message.get('providerID'), 'modelID': message.get('modelID')}))
    if last is None:
        return None
    result = {'tokens': last[1]}
    ref = last[2] or current_ref(base, headers)
    window = next((m.get('contextWindow') for m in catalog(base, headers, directory) if ref and (m['provider'], m['id']) == ref[:2]), None)
    if window:
        result['contextWindow'] = window
        result['percent'] = round(last[1] * 100.0 / window, 1)
    return result


def events(base, headers, directory):
    """Chat's push for this session (crates/herdline-core/src/watch.rs): the
    server's event stream, one 'c' line as it opens and one for each event
    that names the session, so the phone reads it at once. OpenCode: GET
    /api/event, Server-Sent Events of every location (protocol
    groups/event.ts, event.subscribe); Kilo's v1 server: GET /event of the
    session's own directory. Nothing is asked of the server but the stream;
    it runs until the stream ends or the watcher stops it."""
    path = '/api/event' if flavor == 'opencode' else '/event?directory=' + quoted(directory)
    request = urllib.request.Request(base + path, headers=dict(headers, Accept='text/event-stream'), method='GET')
    named = json.dumps(session).encode()
    out = sys.stdout
    with transport.open(request, timeout=None) as stream:
        out.write('c\n')
        out.flush()
        for line in stream:
            if len(line) > BIG:
                break
            if line.startswith(b'data:') and named in line:
                out.write('c\n')
                out.flush()
    return 'ended'


def main():
    if flavor == 'kilo' and op not in KILO_OPS:
        # Kilo's v1 server has no such route here: nothing is asked of it.
        return 'local'
    try:
        base, headers, pid = registration()
    except NoServer:
        # No server for this user's defaults: said as such, for every op.
        return 'no_server'
    except Exception:
        # A registration that cannot be trusted as the one server (another
        # root, two of them, loose permissions): refused, never guessed.
        return 'discovery'
    try:
        directory = verified(base, headers)
        if op == 'events':
            return events(base, headers, directory)
        if op == 'models':
            return models_word(base, headers, directory)
        if op == 'context':
            return 'context\t' + json.dumps(context_of(base, headers, directory), separators=(',', ':'))
        if op in ('set_model', 'set_thinking'):
            change = chosen(base, headers, directory)
            if change is None:
                return 'invalid'
        if op == 'state':
            return 'state\t' + json.dumps(state(base, headers), separators=(',', ':'))
        if op == 'status':
            message_id = json.loads(payload)['id']
            found = listed(base, headers, message_id) or in_history(base, headers, message_id)
            return 'accepted' if found else 'unknown'
        if op == 'children':
            listed_children, more = children(base, headers)
            return ('children_more' if more else 'children') + '\t' + json.dumps(listed_children, separators=(',', ':'))
        if op in ('withdraw', 'promote'):
            inbox_id = json.loads(payload)['id']
            if not listed(base, headers, inbox_id):
                # Already left the queue: nothing to take back or steer.
                return ('withdrawn' if op == 'withdraw' else 'promoted') + '\tfalse'
        if op == 'send':
            sent = json.loads(payload)
            if sent.get('delivery', 'steer') not in DELIVERIES:
                return 'local'
            # Without a verb the prompt starts a turn; a working session
            # takes only the verb the user chose, never one guessed here.
            if 'delivery' not in sent and active(base, headers):
                return 'busy'
            if MEDIA:
                if flavor != 'opencode':
                    return 'local'
                # The staged records and their target, on the command's own
                # stdin (fd 3): read, checked and encoded here, in the
                # process that sends them.
                given_input = GIVEN or os.fdopen(3, 'rb')
                raw = given_input.read(LIMIT + 1)
                if len(raw) > LIMIT:
                    return 'local'
                given = json.loads(raw)
                target = given['target']
                try:
                    sent['files'] = prepare(given['records'], target)
                except MediaRefusal as refusal:
                    return 'media\t' + refusal.code
                # Reading the files took time: the session and the agent
                # process are asked again just before the prompt goes.
                verified(base, headers)
                try:
                    os.kill(target['instance']['pid'], 0)
                except ProcessLookupError:
                    return 'gone'
        if op == 'dialogs':
            entries = [dialog(entry) for entry in open_requests(base, headers, directory)]
            asked = forms(base, headers) if flavor == 'opencode' else questions(base, headers, directory)
            entries += [form_dialog(entry) if flavor == 'opencode' else question_dialog(entry) for entry in asked]
            # Past MAX_DIALOGS the first ones go, marked as such: a pending
            # permission or question past them is never hidden as none.
            word = 'dialogs_more' if len(entries) > MAX_DIALOGS else 'dialogs'
            return word + '\t' + json.dumps(entries[:MAX_DIALOGS], separators=(',', ':'))
        if op in ('submit', 'cancel'):
            asked = json.loads(payload)
            request_id = asked['dialogId']
            if op == 'submit' and request_id.startswith('per'):
                decision = asked['decision']
                if decision not in [value for value, _ in DECISIONS]:
                    return 'invalid'
                if all(entry['id'] != request_id for entry in open_requests(base, headers, directory)):
                    return 'not_open'
            elif flavor == 'opencode' and request_id.startswith('frm_'):
                # The server's own form, re-read: the phone's copy may be old.
                detail = form_detail(base, headers, request_id)
                word = settled(detail)
                if word is not None:
                    return word
                if op == 'submit':
                    if not form_dialog(detail)['submittable']:
                        # A form Chat refused to show is never answered from it.
                        return 'invalid'
                    try:
                        reply = form_answer(detail, asked['answer'])
                    except Invalid:
                        return 'invalid'
            elif flavor == 'kilo' and request_id.startswith('que'):
                entry = next((entry for entry in questions(base, headers, directory) if entry['id'] == request_id), None)
                if entry is None:
                    # Kilo drops a settled question: answered or not, it is gone.
                    return 'not_open'
                if op == 'submit':
                    if not question_dialog(entry)['submittable']:
                        return 'invalid'
                    try:
                        reply = question_answers(entry, asked['answer'])
                    except Invalid:
                        return 'invalid'
            else:
                return 'invalid'
        # Discovery was some reads ago, and a send's files took time: the
        # server must still be alive and in the pane's tree just before the
        # one request that changes anything. Else nothing is asked of it.
        if not ours(pid):
            return 'no_server'
    except urllib.error.HTTPError as error:
        return 'gone' if error.code == 404 else 'auth' if error.code == 401 else 'local'
    except Exception:
        return 'local'
    # From this boundary on, unreadable transport/error responses may hide
    # an admitted change. Never downgrade them to a safe-to-retry refusal.
    try:
        if op in ('set_model', 'set_thinking'):
            provider, model, variant = change
            if flavor == 'opencode':
                ref = {'providerID': provider, 'id': model}
                if variant:
                    ref['variant'] = variant
                # session.ts switchModel: 204 is the model taken for the next turn.
                call(base, headers, 'POST', '/api/session/' + quoted(session) + '/model', {'model': ref})
            else:
                keep_pending(provider, model, variant, ref_of(info.get('model')))
            if op == 'set_model':
                return 'model_set'
            return 'thinking\t' + json.dumps(variant or NO_EFFORT)
        if op == 'send':
            path = '/api/session/' + quoted(session) + '/prompt'
            # One id end to end (pinned fedc6f2): the prompt id is the inbox
            # entry's id and the user message's id (core/session/session.ts:
            # 116-180 admit, inbox.ts:378-402 projectDelivered returns row.id,
            # projector.ts:1013-1039 inserts the user message with it). So
            # status, withdraw and promote ask by this same id.
            result = call(base, headers, 'POST', path, sent, timeout=30)['data']
            if result.get('sessionID') == session and result.get('id') == sent['id']:
                return 'queued'
            return 'doubt'
        if op == 'withdraw':
            call(base, headers, 'DELETE', '/api/session/' + quoted(session) + '/inbox/' + quoted(inbox_id))
            # Cancel is a no-op on an item already delivered, so leaving the
            # inbox alone proves nothing: in the history means it ran.
            if listed(base, headers, inbox_id):
                return 'doubt'
            return 'withdrawn\t' + json.dumps(not in_history(base, headers, inbox_id))
        if op == 'promote':
            path = '/api/session/' + quoted(session) + '/inbox/' + quoted(inbox_id)
            try:
                call(base, headers, 'PATCH', path, {'delivery': 'steer'})
            except urllib.error.HTTPError as error:
                # 404/409 moved nothing (no session, or the entry is no longer
                # queued). An entry already steering conflicts too: the inbox
                # listing it as a steer says it is one.
                if error.code in (404, 409):
                    entry = entry_of(base, headers, inbox_id)
                    return 'promoted\t' + json.dumps(entry is not None and entry.get('delivery') == 'steer')
                return 'doubt'
            # The 204 is the steer (pinned fedc6f2): projectDelivery moves only
            # a row still queued, else LifecycleConflict rolls back to a 409
            # (core/session/inbox.ts:378-402, server/handlers/session.ts:555-566).
            # The wake may drain it before any re-read, so none is made. Unlike
            # DELETE, which swallows the conflict as a 204 (session.ts:545-554).
            return 'promoted\ttrue'
        if op == 'submit' and request_id.startswith('per'):
            if flavor == 'opencode':
                path = '/api/session/' + quoted(session) + '/permission/' + quoted(request_id) + '/reply'
                call(base, headers, 'POST', path, {'decision': decision})
                return 'submitted'
            path = '/permission/' + quoted(request_id) + '/reply?directory=' + quoted(directory)
            # A person answered this on the phone: Kilo's interactive flag.
            done = call(base, headers, 'POST', path, {'reply': decision, 'interactive': True})
            return 'submitted' if done is True else 'doubt'
        if op in ('submit', 'cancel') and flavor == 'opencode':
            path = '/api/session/' + quoted(session) + '/form/' + quoted(request_id)
            try:
                if op == 'submit':
                    # session.ts:768: 204 is this answer taken, once.
                    call(base, headers, 'POST', path + '/reply', {'answer': reply})
                    return 'submitted'
                # session.ts:784: the message tells the asker why.
                call(base, headers, 'DELETE', path + '?message=' + quoted('Declined in Herdline Chat'))
            except urllib.error.HTTPError as error:
                # A refusal changed nothing; the re-read says what holds now.
                word = settled(form_detail(base, headers, request_id))
                if word is not None:
                    return word
                return 'invalid' if op == 'submit' and error.code == 400 else 'doubt'
            # A cancel is confirmed by the state, not the 204.
            word = settled(form_detail(base, headers, request_id))
            if word == 'not_open':
                return 'cancelled'
            return word or 'doubt'
        if op in ('submit', 'cancel'):
            # groups/question.ts reply/reject: true is done; 404 is gone.
            path = '/question/' + quoted(request_id) + ('/reply' if op == 'submit' else '/reject') + '?directory=' + quoted(directory)
            try:
                done = call(base, headers, 'POST', path, {'answers': reply} if op == 'submit' else None)
            except urllib.error.HTTPError as error:
                if error.code == 404:
                    return 'not_open'
                return 'invalid' if op == 'submit' and error.code == 400 else 'doubt'
            return ('submitted' if op == 'submit' else 'cancelled') if done is True else 'doubt'
        if op == 'abort':
            if flavor == 'opencode':
                stopped = call(base, headers, 'POST', '/api/session/' + quoted(session) + '/interrupt')['interrupted']
            else:
                stopped = call(base, headers, 'POST', '/session/' + quoted(session) + '/abort')
            if isinstance(stopped, bool):
                return 'aborted\t' + json.dumps(stopped)
            return 'doubt'
        return 'doubt'
    except urllib.error.HTTPError as error:
        # The request this reply names is no longer open: nothing changed.
        if op == 'submit' and error.code == 404:
            return 'not_open'
        return 'doubt'
    except Exception:
        return 'doubt'


try:
    print(main())
except Exception:
    print('local')
