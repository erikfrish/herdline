"""codex_ctl.py against fake_codex.py: a fake shared server that speaks codex
0.173's method names over the WebSocket its control socket speaks."""
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).parent
SCRIPT = HERE / 'codex_ctl.py'
THREAD = '0195f3a2-7c41-7d2e-9b1a-3f6c2d8e4a12'
RID = '11111111-1111-4111-8111-111111111111'


class Fake(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory(prefix='herdline-codex-')
        self.addCleanup(self.dir.cleanup)
        root = Path(self.dir.name)
        self.home = root / '.codex'
        (self.home / 'app-server-control').mkdir(parents=True)
        (self.home / 'app-server-control' / 'app-server-control.sock').touch()
        self.state_path = root / 'state.json'
        self.codex = root / 'codex'
        self.codex.write_text('#!/bin/sh\nexec %s -B %s "$@"\n' % (sys.executable, HERE / 'fake_codex.py'))
        self.codex.chmod(self.codex.stat().st_mode | stat.S_IXUSR)
        self.state = {'threads': {THREAD: {'status': 'idle', 'cwd': '/work', 'model': 'gpt-6.2-sol', 'effort': 'low'}}}

    def save(self):
        self.state_path.write_text(json.dumps(self.state))

    def load(self):
        return json.loads(self.state_path.read_text())

    def run_op(self, op, deliver='auto', text='hello', images='[]', payload='{}', thread=THREAD):
        self.save()
        env = {'HOME': self.dir.name, 'CODEX_HOME': str(self.home), 'PATH': '/usr/bin:/bin', 'FAKE_CODEX_STATE': str(self.state_path)}
        out = subprocess.check_output(
            [sys.executable, '-B', str(SCRIPT), str(self.codex), op, thread, RID, deliver, text, images, payload],
            env=env, text=True, timeout=30,
        )
        self.assertEqual(out.count('\n'), 1)
        word, _, body = out.rstrip('\n').partition('\t')
        self.state = self.load()
        return word, json.loads(body)

    def methods(self):
        return [m for m, _ in self.load().get('log', [])]

    def working(self, flags=None, queue=None):
        thread = self.state['threads'][THREAD]
        thread['status'] = 'active'
        thread['flags'] = flags or []
        thread['turns'] = [{'id': 'turn1', 'status': 'inProgress', 'items': []}]
        thread['queue'] = queue or []


class Sends(Fake):
    def test_idle_starts_a_turn_named_by_the_request_id(self):
        word, state = self.run_op('send')
        self.assertEqual(word, 'accepted')
        self.assertEqual(state, {'idle': False, 'queued': []})
        start = next(p for m, p in self.load()['log'] if m == 'turn/start')
        self.assertEqual(start['clientUserMessageId'], RID)
        self.assertEqual(start['input'][0]['text'], 'hello')

    def test_working_is_steered_and_steer_on_idle_is_refused(self):
        self.working()
        word, _ = self.run_op('send')
        self.assertEqual(word, 'accepted')
        steer = next(p for m, p in self.load()['log'] if m == 'turn/steer')
        self.assertEqual(steer['expectedTurnId'], 'turn1')
        self.state = {'threads': {THREAD: {'status': 'idle'}}}
        self.assertEqual(self.run_op('send', deliver='steer')[0], 'not_working')
        self.assertNotIn('turn/start', self.methods())

    def test_queue_adds_behind_a_working_turn_and_is_listed_then_withdrawn(self):
        self.working()
        word, state = self.run_op('send', deliver='queue')
        self.assertEqual(word, 'accepted')
        self.assertEqual(state['queued'][0]['requestId'], RID)
        self.assertEqual(self.run_op('status')[0], 'accepted')
        word, body = self.run_op('withdraw')
        self.assertEqual((word, body['withdrawn']), ('withdrawn', True))
        self.assertEqual(self.run_op('state')[1]['queued'], [])

    def test_an_open_approval_blocks_a_send_but_not_a_queue(self):
        self.working(flags=['waitingOnApproval'])
        self.assertEqual(self.run_op('send')[0], 'blocked')
        self.assertEqual(self.run_op('send', deliver='queue')[0], 'accepted')

    def test_promote_moves_a_queued_entry_into_the_running_turn(self):
        self.working(queue=[{'id': 'q1', 'input': [{'type': 'text', 'text': 'later'}], 'clientUserMessageId': RID}])
        word, promoted = self.run_op('promote')
        self.assertEqual((word, promoted), ('promoted', True))
        steer = next(p for m, p in self.load()['log'] if m == 'turn/steer')
        self.assertEqual(steer['input'][0]['text'], 'later')
        self.assertEqual(self.load()['threads'][THREAD]['queue'], [])

    def test_a_thread_the_server_has_not_loaded_is_never_acted_on(self):
        self.state['threads'][THREAD]['status'] = 'notLoaded'
        self.assertEqual(self.run_op('send')[0], 'notloaded')
        self.assertEqual(self.run_op('models')[0], 'notloaded')
        self.assertEqual(set(self.methods()), {'initialize', 'initialized', 'thread/read'})

    def test_no_socket_means_no_server_and_nothing_runs(self):
        (self.home / 'app-server-control' / 'app-server-control.sock').unlink()
        self.assertEqual(self.run_op('send')[0], 'nodaemon')


class Stop(Fake):
    def test_stop_interrupts_the_running_turn(self):
        self.working()
        word, aborted = self.run_op('abort')
        self.assertEqual((word, aborted), ('aborted', True))
        interrupt = next(p for m, p in self.load()['log'] if m == 'turn/interrupt')
        self.assertEqual(interrupt, {'threadId': THREAD, 'turnId': 'turn1'})
        self.assertEqual(self.load()['threads'][THREAD]['turns'][0]['status'], 'interrupted')

    def test_stop_on_an_idle_thread_asks_nothing_of_it(self):
        self.assertEqual(self.run_op('abort'), ('aborted', False))
        self.assertNotIn('turn/interrupt', self.methods())


class ModelControls(Fake):
    def test_models_lists_visible_ones_with_the_current_and_its_efforts(self):
        word, found = self.run_op('models')
        self.assertEqual(word, 'models')
        self.assertEqual([m['id'] for m in found['items']], ['gpt-6.2-sol', 'gpt-6-mini'])
        self.assertEqual(found['current']['id'], 'gpt-6.2-sol')
        self.assertEqual(found['levels'], ['low', 'medium', 'high'])
        self.assertEqual(found['thinking'], 'low')
        self.assertNotIn('default', found['items'][0])

    def test_set_model_keeps_the_effort_where_the_new_model_has_it(self):
        self.state['threads'][THREAD]['effort'] = 'medium'
        self.assertEqual(self.run_op('set_model', payload=json.dumps({'provider': 'openai', 'model': 'gpt-6-mini'}))[0], 'model_set')
        update = next(p for m, p in self.load()['log'] if m == 'thread/settings/update')
        self.assertEqual(update, {'threadId': THREAD, 'model': 'gpt-6-mini', 'effort': 'medium'})
        self.state['threads'][THREAD]['effort'] = 'high'
        self.run_op('set_model', payload=json.dumps({'provider': 'openai', 'model': 'gpt-6-mini'}))
        update = [p for m, p in self.load()['log'] if m == 'thread/settings/update'][-1]
        # high is not one of the mini's: it falls to the model's own default.
        self.assertEqual(update['effort'], 'low')

    def test_a_model_or_effort_the_server_does_not_list_is_refused_unsent(self):
        self.assertEqual(self.run_op('set_model', payload=json.dumps({'provider': 'openai', 'model': 'secret'}))[0], 'invalid')
        self.assertEqual(self.run_op('set_thinking', payload=json.dumps({'level': 'max'}))[0], 'invalid')
        self.assertNotIn('thread/settings/update', self.methods())

    def test_set_thinking_changes_only_the_effort(self):
        self.assertEqual(self.run_op('set_thinking', payload=json.dumps({'level': 'high'})), ('thinking', 'high'))
        update = next(p for m, p in self.load()['log'] if m == 'thread/settings/update')
        self.assertEqual(update, {'threadId': THREAD, 'effort': 'high'})

    def test_context_is_the_last_token_count_of_the_threads_own_rollout(self):
        rollout = self.home / 'sessions' / '2026' / '12' / '03' / ('rollout-2026-12-03T10-00-00-%s.jsonl' % THREAD)
        rollout.parent.mkdir(parents=True)
        rows = [
            {'type': 'event_msg', 'payload': {'type': 'token_count', 'info': {'last_token_usage': {'total_tokens': 10}, 'model_context_window': 1000}}},
            {'type': 'event_msg', 'payload': {'type': 'token_count', 'info': {'last_token_usage': {'total_tokens': 250}, 'model_context_window': 1000}}},
            {'type': 'event_msg', 'payload': {'type': 'token_count', 'info': None}},
        ]
        rollout.write_text('\n'.join(json.dumps(r) for r in rows) + '\n')
        self.state['threads'][THREAD]['path'] = str(rollout)
        self.assertEqual(self.run_op('context'), ('context', {'tokens': 250, 'contextWindow': 1000, 'percent': 25.0}))

    def test_context_never_reads_a_file_outside_the_sessions_folder(self):
        elsewhere = Path(self.dir.name) / 'x.jsonl'
        elsewhere.write_text(json.dumps({'type': 'event_msg', 'payload': {'type': 'token_count', 'info': {'last_token_usage': {'total_tokens': 5}}}}) + '\n')
        self.state['threads'][THREAD]['path'] = str(elsewhere)
        self.assertEqual(self.run_op('context'), ('context', None))
        self.state['threads'][THREAD].pop('path')
        self.assertEqual(self.run_op('context'), ('context', None))


COMMAND = {'id': 7, 'method': 'item/commandExecution/requestApproval', 'params': {
    'threadId': THREAD, 'turnId': 'turn1', 'itemId': 'call_1', 'command': 'rm -rf build', 'cwd': '/work', 'reason': 'clean',
    'availableDecisions': ['accept', 'decline']}}
QUESTION = {'id': 8, 'method': 'item/tool/requestUserInput', 'params': {
    'threadId': THREAD, 'turnId': 'turn1', 'itemId': 'call_2', 'isBlocking': True, 'questions': [
        {'id': 'color', 'header': 'Color', 'question': 'Which?', 'options': [{'label': 'red', 'description': 'warm'}, {'label': 'blue', 'description': 'cool'}]},
        {'id': 'why', 'header': 'Why', 'question': 'Because?'}]}}


class Dialogs(Fake):
    def test_no_open_request_is_an_empty_list_and_never_rejoins_the_thread(self):
        self.working()
        self.assertEqual(self.run_op('dialogs'), ('dialogs', []))
        self.assertNotIn('thread/resume', self.methods())

    def test_an_approval_and_a_question_are_dialogs_keyed_by_their_item(self):
        self.working(flags=['waitingOnApproval', 'waitingOnUserInput'])
        self.state['pending'] = [COMMAND, QUESTION]
        word, dialogs = self.run_op('dialogs')
        self.assertEqual(word, 'dialogs')
        self.assertEqual(sorted(d['dialogId'] for d in dialogs), ['percx_call_1', 'quecx_call_2'])
        permission = next(d for d in dialogs if d['kind'] == 'permission')
        # The server offered no acceptForSession, so Always is not shown.
        self.assertEqual([o['value'] for o in permission['form']['fields'][0]['options']], ['once', 'reject'])
        form = next(d for d in dialogs if d['kind'] == 'form')
        self.assertEqual([f['kind'] for f in form['form']['fields']], ['choice', 'text'])
        self.assertTrue(form['submittable'])
        # Listing answers nothing and leaves the thread's subscription as it was.
        self.assertEqual(len(self.load()['pending']), 2)
        self.assertIn('thread/unsubscribe', self.methods())

    def test_an_approval_decision_is_the_servers_own_word(self):
        self.working(flags=['waitingOnApproval'])
        self.state['pending'] = [COMMAND]
        word, _ = self.run_op('submit', payload=json.dumps({'dialogId': 'percx_call_1', 'decision': 'once'}))
        self.assertEqual(word, 'submitted')
        self.assertEqual(self.load()['answers'], {'7': {'decision': 'accept'}})
        self.assertEqual(self.load()['pending'], [])

    def test_a_decision_the_request_did_not_offer_is_refused_unsent(self):
        self.working(flags=['waitingOnApproval'])
        self.state['pending'] = [COMMAND]
        word, _ = self.run_op('submit', payload=json.dumps({'dialogId': 'percx_call_1', 'decision': 'always'}))
        self.assertEqual(word, 'invalid')
        self.assertEqual(len(self.load()['pending']), 1)

    def test_a_form_answer_is_the_servers_answers_by_question_id(self):
        self.working(flags=['waitingOnUserInput'])
        self.state['pending'] = [QUESTION]
        answer = {'q0': 'blue', 'q1': 'because'}
        self.assertEqual(self.run_op('submit', payload=json.dumps({'dialogId': 'quecx_call_2', 'answer': answer}))[0], 'submitted')
        self.assertEqual(self.load()['answers'], {'8': {'answers': {'color': {'answers': ['blue']}, 'why': {'answers': ['because']}}}})

    def test_an_answer_that_fits_no_question_is_invalid_and_a_gone_one_is_not_open(self):
        self.working(flags=['waitingOnUserInput'])
        self.state['pending'] = [QUESTION]
        for data in ({'q0': 'green', 'q1': 'x'}, {'q0': 'red'}, {'q0': 'red', 'q1': 'x', 'q2': 'y'}):
            word, _ = self.run_op('submit', payload=json.dumps({'dialogId': 'quecx_call_2', 'answer': data}))
            self.assertEqual(word, 'invalid')
        self.assertEqual(self.run_op('submit', payload=json.dumps({'dialogId': 'quecx_call_9', 'answer': {}}))[0], 'not_open')
        self.assertEqual(len(self.load()['pending']), 1)

    def test_cancel_declines_a_question_with_empty_answers_and_never_an_approval(self):
        self.working(flags=['waitingOnUserInput', 'waitingOnApproval'])
        self.state['pending'] = [QUESTION, COMMAND]
        self.assertEqual(self.run_op('cancel', payload=json.dumps({'dialogId': 'percx_call_1'}))[0], 'invalid')
        self.assertEqual(self.run_op('cancel', payload=json.dumps({'dialogId': 'quecx_call_2'}))[0], 'cancelled')
        self.assertEqual(self.load()['answers'], {'8': {'answers': {'color': {'answers': []}, 'why': {'answers': []}}}})


if __name__ == '__main__':
    unittest.main()
