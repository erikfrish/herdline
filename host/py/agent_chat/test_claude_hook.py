import base64
import importlib.util
import io
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from contextlib import redirect_stdout

HERE = os.path.dirname(os.path.abspath(__file__))
HOOK = os.path.join(HERE, '..', '..', 'claude', 'herdline-claude-hook.py')
CTL = os.path.join(HERE, 'claude_ctl.py')
INSTALLER = os.path.join(HERE, '..', 'herdr', 'install_claude_hook.py')


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


hook = load(HOOK, 'claude_hook')
ctl = load(CTL, 'claude_ctl')
installer = load(INSTALLER, 'install_claude_hook')

PERMISSION = {
    'hook_event_name': 'PermissionRequest', 'session_id': 's1', 'cwd': '/w', 'tool_name': 'Bash',
    'tool_input': {'command': 'rm -rf x', 'description': 'remove x'},
    'permission_suggestions': [{'type': 'addRules', 'destination': 'session',
                                'rules': [{'toolName': 'Bash', 'ruleContent': 'rm:*'}]}],
}
QUESTION = {
    'hook_event_name': 'PreToolUse', 'session_id': 's1', 'tool_name': 'AskUserQuestion', 'tool_use_id': 't1',
    'tool_input': {'questions': [
        {'question': 'Which db?', 'header': 'DB', 'multiSelect': False,
         'options': [{'label': 'pg', 'description': 'Postgres'}, {'label': 'sqlite', 'description': ''}]},
        {'question': 'Which extras?', 'header': 'X', 'multiSelect': True,
         'options': [{'label': 'a', 'description': ''}, {'label': 'b', 'description': ''}]}]},
}


def slurp(path, mode='r'):
    with open(path, mode) as handle:
        return handle.read()


def spill(path, text):
    with open(path, 'w') as handle:
        handle.write(text)


class Home:
    def __init__(self, test, attached=True):
        self.dir = tempfile.TemporaryDirectory()
        test.addCleanup(self.dir.cleanup)
        self.path = self.dir.name
        self.env = {'HOME': self.path, 'HERDR_ENV': '1', 'HERDR_PANE_ID': 'w1:p1'}
        self.base = os.path.join(self.path, '.herdline-chat', 'claude')
        os.makedirs(self.base)
        if attached:
            self.touch()

    def touch(self, pane='w1_p1'):
        folder = os.path.join(self.base, 'panes', pane)
        os.makedirs(folder, exist_ok=True)
        open(os.path.join(folder, 'attached'), 'a').close()
        os.utime(os.path.join(folder, 'attached'))

    def folder(self):
        return os.path.join(self.base, 'panes', 'w1_p1')

    def ctl(self, op, payload=None):
        out = io.StringIO()
        with redirect_stdout(out):
            line = ctl.main([op, 'w1:p1', json.dumps(payload or {})], self.path, time.time())
        word, _, body = line.partition('\t')
        return word, json.loads(body)


class GuardTests(unittest.TestCase):
    def test_outside_herdr_or_without_phone_does_nothing(self):
        home = Home(self)
        for env in ({'HOME': home.path}, {**home.env, 'HERDR_ENV': '0'}, {**home.env, 'HERDR_PANE_ID': ''}):
            self.assertIsNone(hook.run(PERMISSION, env, wait=0.5))
        self.assertEqual(['attached'], os.listdir(home.folder()))
        stale = Home(self, attached=False)
        self.assertIsNone(hook.run(PERMISSION, stale.env, wait=0.5))
        old = time.time() - hook.ATTACH_TTL - 5
        os.utime(os.path.join(home.folder(), 'attached'), (old, old))
        self.assertIsNone(hook.run(PERMISSION, home.env, wait=0.5))

    def test_a_phone_watching_one_pane_leaves_another_panes_prompt_to_claude(self):
        # The phone reads pane A's dialogs; Claude in pane B asks: B's prompt is
        # Claude's own at once, never filed where nobody reads it.
        home = Home(self, attached=False)
        home.ctl('dialogs')
        slept = []
        other = {**home.env, 'HERDR_PANE_ID': 'w1:p2'}
        self.assertIsNone(hook.run(PERMISSION, other, wait=100, sleep=slept.append))
        self.assertEqual([], slept)
        self.assertFalse(os.path.exists(os.path.join(home.base, 'panes', 'w1_p2')))
        # Pane A itself still waits for the phone.
        clock = {'now': time.time()}
        result = hook.run(PERMISSION, home.env, wait=1, clock=lambda: clock['now'],
                          sleep=lambda s: (slept.append(s), clock.update(now=clock['now'] + s)))
        self.assertIsNone(result)
        self.assertTrue(slept)

    def test_a_core_terminal_is_filed_under_its_address_and_answered_there(self):
        # herdr-core exports no pane: the terminal address names it.
        home = Home(self)
        env = {'HOME': home.path, 'HC_TERMINAL_ID': 't41'}
        home.touch('core_t41')
        result = {}
        thread = threading.Thread(target=lambda: result.update(out=hook.run(PERMISSION, env, wait=10)))
        thread.start()
        try:
            deadline = time.time() + 5
            dialogs = []
            while time.time() < deadline and not dialogs:
                out = io.StringIO()
                with redirect_stdout(out):
                    line = ctl.main(['dialogs', 'core:t41', '{}'], home.path, time.time())
                dialogs = json.loads(line.partition('\t')[2])
                time.sleep(0.05)
            self.assertEqual(1, len(dialogs))
            with redirect_stdout(io.StringIO()):
                ctl.main(['submit', 'core:t41', json.dumps({'dialogId': dialogs[0]['dialogId'], 'decision': 'once'})],
                         home.path, time.time())
        finally:
            thread.join(15)
        self.assertEqual({'behavior': 'allow'}, result['out']['hookSpecificOutput']['decision'])

    def test_other_events_and_tools_are_left_alone(self):
        home = Home(self)
        self.assertIsNone(hook.run({**PERMISSION, 'tool_name': 'AskUserQuestion'}, home.env, wait=0.5))
        self.assertIsNone(hook.run({**QUESTION, 'tool_name': 'Bash'}, home.env, wait=0.5))
        self.assertIsNone(hook.run({'hook_event_name': 'Stop'}, home.env, wait=0.5))
        bad = {**QUESTION, 'tool_input': {'questions': 'nope'}}
        self.assertIsNone(hook.run(bad, home.env, wait=0.5))

    def test_script_fails_open_on_garbage_stdin(self):
        home = Home(self)
        result = subprocess.run([sys.executable, HOOK], input='not json', capture_output=True, text=True,
                                env={**os.environ, **home.env})
        self.assertEqual((0, ''), (result.returncode, result.stdout))


class HandshakeTests(unittest.TestCase):
    def run_hook(self, home, event, act, wait=10):
        result = {}

        def target():
            result['out'] = hook.run(event, home.env, wait=wait)

        thread = threading.Thread(target=target)
        thread.start()
        try:
            deadline = time.time() + 5
            while time.time() < deadline:
                word, dialogs = home.ctl('dialogs')
                if dialogs:
                    break
                time.sleep(0.05)
            act(dialogs)
        finally:
            thread.join(15)
        return result['out']

    def test_permission_allow_once(self):
        home = Home(self)
        seen = {}

        def act(dialogs):
            seen['dialogs'] = dialogs
            self.assertEqual(('submitted', None), home.ctl('submit', {'dialogId': dialogs[0]['dialogId'], 'decision': 'once'}))

        out = self.run_hook(home, PERMISSION, act)
        dialog = seen['dialogs'][0]
        self.assertEqual(('permission', 'Bash'), (dialog['kind'], dialog['title']))
        self.assertTrue(dialog['dialogId'].startswith('per_'))
        self.assertEqual('remove x\nrm -rf x', dialog['form']['sections'][0]['blocks'][0]['text'])
        self.assertEqual(['once', 'always', 'reject'], [o['value'] for o in dialog['form']['fields'][0]['options']])
        self.assertEqual({'hookSpecificOutput': {'hookEventName': 'PermissionRequest', 'decision': {'behavior': 'allow'}}}, out)
        # Settled requests leave nothing behind.
        self.assertEqual(['attached'], os.listdir(home.folder()))

    def test_permission_always_carries_the_suggestions_and_reject_denies(self):
        home = Home(self)
        out = self.run_hook(home, PERMISSION, lambda d: home.ctl('submit', {'dialogId': d[0]['dialogId'], 'decision': 'always'}))
        decision = out['hookSpecificOutput']['decision']
        self.assertEqual('allow', decision['behavior'])
        self.assertEqual(PERMISSION['permission_suggestions'], decision['updatedPermissions'])
        out = self.run_hook(home, PERMISSION, lambda d: home.ctl('submit', {'dialogId': d[0]['dialogId'], 'decision': 'reject'}))
        self.assertEqual('deny', out['hookSpecificOutput']['decision']['behavior'])

    def test_without_suggestions_always_is_not_offered(self):
        home = Home(self)
        event = {k: v for k, v in PERMISSION.items() if k != 'permission_suggestions'}
        seen = {}

        def act(dialogs):
            seen['d'] = dialogs
            self.assertEqual('invalid', home.ctl('submit', {'dialogId': dialogs[0]['dialogId'], 'decision': 'always'})[0])
            home.ctl('submit', {'dialogId': dialogs[0]['dialogId'], 'decision': 'once'})

        self.run_hook(home, event, act)
        self.assertEqual(['once', 'reject'], [o['value'] for o in seen['d'][0]['form']['fields'][0]['options']])

    def test_question_answers_become_updated_input(self):
        home = Home(self)
        seen = {}

        def act(dialogs):
            seen['d'] = dialogs[0]
            answer = {'q0': 'pg', 'q1': ['a', 'b']}
            self.assertEqual('submitted', home.ctl('submit', {'dialogId': dialogs[0]['dialogId'], 'answer': answer})[0])
            # A second answer to a settled request does not replace the first.
            self.assertEqual('answered', home.ctl('submit', {'dialogId': dialogs[0]['dialogId'], 'answer': answer})[0])

        out = self.run_hook(home, QUESTION, act)
        self.assertEqual(('form', True), (seen['d']['kind'], seen['d']['cancellable']))
        self.assertTrue(seen['d']['dialogId'].startswith('que_'))
        self.assertEqual([True, False], [f['multi'] for f in reversed(seen['d']['form']['fields'])])
        specific = out['hookSpecificOutput']
        self.assertEqual('allow', specific['permissionDecision'])
        self.assertEqual({'Which db?': 'pg', 'Which extras?': 'a, b'}, specific['updatedInput']['answers'])
        self.assertEqual(QUESTION['tool_input']['questions'], specific['updatedInput']['questions'])

    def test_question_needs_every_answer_and_can_be_declined(self):
        home = Home(self)

        def act(dialogs):
            did = dialogs[0]['dialogId']
            self.assertEqual('invalid', home.ctl('submit', {'dialogId': did, 'answer': {'q0': 'pg'}})[0])
            self.assertEqual('invalid', home.ctl('submit', {'dialogId': did, 'answer': {'q0': ['pg', 'sqlite'], 'q1': 'a'}})[0])
            self.assertEqual('cancelled', home.ctl('cancel', {'dialogId': did})[0])

        out = self.run_hook(home, QUESTION, act)
        self.assertEqual('deny', out['hookSpecificOutput']['permissionDecision'])

    def test_timeout_falls_back_to_claude_and_cleans_up(self):
        home = Home(self)
        started = time.time()
        self.assertIsNone(hook.run(PERMISSION, home.env, wait=0.5))
        self.assertLess(time.time() - started, 5)
        self.assertEqual(['attached'], os.listdir(home.folder()))
        # And a phone that was never there to answer lists nothing afterwards.
        self.assertEqual(('dialogs', []), home.ctl('dialogs'))

    def test_phone_detaching_ends_the_wait(self):
        home = Home(self)
        clock = {'now': time.time()}

        def tick(seconds):
            clock['now'] += seconds

        result = hook.run(PERMISSION, home.env, wait=1000, clock=lambda: clock['now'], sleep=tick)
        # The marker's mtime is real time, so the fake clock ages it out.
        self.assertIsNone(result)
        self.assertEqual(['attached'], os.listdir(home.folder()))

    def test_a_dead_hook_is_not_listed(self):
        home = Home(self)
        os.makedirs(home.folder(), exist_ok=True)
        request = {'id': 'per_' + '0' * 24, 'kind': 'permission', 'tool_name': 'Bash', 'options': ['once', 'reject'],
                   'created': time.time(), 'expires': time.time() + 100, 'hook_pid': 2 ** 22 + 12345}
        with open(os.path.join(home.folder(), request['id'] + '.json'), 'w') as out:
            json.dump(request, out)
        self.assertEqual(('dialogs', []), home.ctl('dialogs'))
        self.assertEqual(['attached'], os.listdir(home.folder()))

    def test_ctl_marks_only_its_pane_attached(self):
        home = Home(self, attached=False)
        self.assertFalse(hook.attached(home.folder(), time.time()))
        home.ctl('dialogs')
        self.assertTrue(hook.attached(home.folder(), time.time()))
        self.assertFalse(hook.attached(os.path.join(home.base, 'panes', 'w1_p2'), time.time()))


class InstallerTests(unittest.TestCase):
    def run_installer(self, home, action):
        script = slurp(HOOK, 'rb')
        result = subprocess.run([sys.executable, INSTALLER, action] + (['-'] if action == 'install' else []),
                                input=base64.b64encode(script).decode(), capture_output=True, text=True,
                                env={**os.environ, 'HOME': home})
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout.strip().splitlines()[-1])

    def settings(self, home):
        return os.path.join(home, '.claude', 'settings.json')

    def seed(self, home, value):
        os.makedirs(os.path.join(home, '.claude'))
        text = json.dumps(value, indent=2) + '\n'
        with open(self.settings(home), 'w') as out:
            out.write(text)
        return text

    def test_install_is_idempotent_and_uninstall_restores_the_file(self):
        with tempfile.TemporaryDirectory() as home:
            other = {'type': 'command', 'command': "bash '/x/herdr-agent-state.sh' session", 'timeout': 10}
            original = self.seed(home, {
                'model': 'opus',
                'hooks': {'SessionStart': [{'hooks': [other]}],
                          'PreToolUse': [{'matcher': 'Bash', 'hooks': [{'type': 'command', 'command': 'true'}]}]}})
            self.assertEqual('absent', self.run_installer(home, 'status')['state'])
            self.assertEqual('installed', self.run_installer(home, 'install')['state'])
            first = slurp(self.settings(home))
            self.assertEqual('installed', self.run_installer(home, 'install')['state'])
            self.assertEqual(first, slurp(self.settings(home)))
            self.assertEqual('installed', self.run_installer(home, 'status')['state'])
            value = json.loads(first)
            script = os.path.join(home, '.claude', 'hooks', 'herdline-claude-hook.py')
            mine = {'type': 'command', 'command': "python3 '%s'" % script, 'timeout': 300}
            self.assertEqual({'matcher': '*', 'hooks': [mine]}, value['hooks']['PermissionRequest'][0])
            self.assertEqual({'matcher': 'AskUserQuestion', 'hooks': [mine]}, value['hooks']['PreToolUse'][1])
            self.assertEqual([{'hooks': [other]}], value['hooks']['SessionStart'])
            self.assertEqual('opus', value['model'])
            self.assertTrue(os.access(script, os.X_OK))
            self.assertEqual(original, slurp(self.settings(home) + '.herdline-backup'))
            self.assertEqual('absent', self.run_installer(home, 'uninstall')['state'])
            self.assertEqual(original, slurp(self.settings(home)))
            self.assertFalse(os.path.exists(script))

    def test_fresh_home_is_left_as_found(self):
        with tempfile.TemporaryDirectory() as home:
            self.run_installer(home, 'install')
            self.assertTrue(os.path.exists(self.settings(home)))
            self.run_installer(home, 'uninstall')
            self.assertFalse(os.path.exists(self.settings(home)))

    def test_unreadable_settings_are_never_changed(self):
        with tempfile.TemporaryDirectory() as home:
            os.makedirs(os.path.join(home, '.claude'))
            with open(self.settings(home), 'w') as out:
                out.write('{ broken')
            self.assertEqual('error', self.run_installer(home, 'install')['state'])
            self.assertEqual('{ broken', slurp(self.settings(home)))
            self.assertEqual('error', self.run_installer(home, 'uninstall')['state'])

    def test_an_old_entry_is_updated_in_place(self):
        with tempfile.TemporaryDirectory() as home:
            old = {'type': 'command', 'command': "python3 '/old/herdline-claude-hook.py'", 'timeout': 5}
            self.seed(home, {'hooks': {'PermissionRequest': [{'matcher': '*', 'hooks': [old]}]}})
            self.assertEqual('outdated', self.run_installer(home, 'status')['state'])
            self.run_installer(home, 'install')
            value = json.loads(slurp(self.settings(home)))
            self.assertEqual(1, len(value['hooks']['PermissionRequest']))
            self.assertEqual(300, value['hooks']['PermissionRequest'][0]['hooks'][0]['timeout'])

    def test_disabled_hooks_are_reported(self):
        with tempfile.TemporaryDirectory() as home:
            self.run_installer(home, 'install')
            value = json.loads(slurp(self.settings(home)))
            value['disableAllHooks'] = True
            spill(self.settings(home), json.dumps(value))
            self.assertEqual('disabled', self.run_installer(home, 'status')['state'])

    def test_an_older_installed_script_is_outdated(self):
        with tempfile.TemporaryDirectory() as home:
            self.run_installer(home, 'install')
            script = os.path.join(home, '.claude', 'hooks', 'herdline-claude-hook.py')
            spill(script, slurp(script).replace('HERDLINE_INTEGRATION_VERSION=%d' % installer.VERSION,
                                                'HERDLINE_INTEGRATION_VERSION=1'))
            self.assertEqual('outdated', self.run_installer(home, 'status')['state'])

    def test_a_symlinked_settings_file_stays_a_symlink(self):
        with tempfile.TemporaryDirectory() as home:
            dotfiles = os.path.join(home, 'dotfiles')
            os.makedirs(dotfiles)
            target = os.path.join(dotfiles, 'settings.json')
            spill(target, '{"model": "opus"}\n')
            os.makedirs(os.path.join(home, '.claude'))
            os.symlink(target, self.settings(home))
            self.run_installer(home, 'install')
            self.assertTrue(os.path.islink(self.settings(home)))
            self.assertIn('PermissionRequest', json.loads(slurp(target))['hooks'])
            self.run_installer(home, 'uninstall')
            self.assertTrue(os.path.islink(self.settings(home)))
            self.assertEqual({'model': 'opus'}, json.loads(slurp(target)))


if __name__ == '__main__':
    unittest.main()
