import base64
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
INSTALLER = os.path.join(HERE, 'install_gemini_launcher.py')
GEMINI = os.path.join(HERE, '..', '..', 'gemini')
NAMES = ('wrapper.js', 'sidecar.js', 'hook.js')


def payload():
    out = {}
    for name in NAMES:
        with open(os.path.join(GEMINI, name), 'rb') as handle:
            out[name] = base64.b64encode(handle.read()).decode()
    return json.dumps(out)


def run(home, action, stdin=''):
    env = {'HOME': home, 'PATH': os.path.join(home, 'nowhere')}
    done = subprocess.run([sys.executable, INSTALLER, action] + (['-'] if action == 'install' else []),
                          input=stdin, capture_output=True, text=True, env=env)
    assert done.returncode == 0, done.stderr
    return json.loads(done.stdout.strip().splitlines()[-1])


def tree(home):
    found = {}
    for root, _, files in os.walk(home):
        for name in files:
            path = os.path.join(root, name)
            if os.path.islink(path):
                found[os.path.relpath(path, home)] = os.readlink(path)
            else:
                with open(path, 'rb') as handle:
                    found[os.path.relpath(path, home)] = handle.read()
    return found


class InstallGeminiLauncher(unittest.TestCase):
    def home(self, version='0.68.0', settings=None):
        dir = tempfile.TemporaryDirectory()
        self.addCleanup(dir.cleanup)
        home = os.path.realpath(dir.name)
        package = os.path.join(home, 'lib', 'node_modules', '@google', 'gemini-cli')
        os.makedirs(os.path.join(package, 'bundle'))
        with open(os.path.join(package, 'package.json'), 'w') as handle:
            json.dump({'version': version}, handle)
        bundle = os.path.join(package, 'bundle', 'gemini.js')
        with open(bundle, 'w') as handle:
            handle.write('// gemini\n')
        os.chmod(bundle, 0o755)
        os.makedirs(os.path.join(home, '.bun', 'bin'))
        os.symlink(bundle, os.path.join(home, '.bun', 'bin', 'gemini'))
        if settings is not None:
            os.makedirs(os.path.join(home, '.gemini'))
            with open(os.path.join(home, '.gemini', 'settings.json'), 'w') as handle:
                handle.write(settings)
        return home, bundle

    def test_install_is_idempotent_and_uninstall_restores_the_home(self):
        original = '{\n  "theme": "x",\n  "hooks": {\n    "SessionStart": [\n      {\n        "hooks": [\n          {\n            "name": "mine",\n            "type": "command",\n            "command": "true"\n          }\n        ]\n      }\n    ]\n  }\n}\n'
        home, bundle = self.home(settings=original)
        before = tree(home)
        self.assertEqual('absent', run(home, 'status')['state'])
        first = run(home, 'install', payload())
        self.assertEqual(('installed', bundle), (first['state'], first['bundle']))
        installed = tree(home)
        self.assertEqual('installed', run(home, 'status')['state'])
        self.assertEqual('installed', run(home, 'install', payload())['state'])
        self.assertEqual(installed, tree(home))
        settings = json.load(open(os.path.join(home, '.gemini', 'settings.json')))
        for event in ('SessionStart', 'SessionEnd'):
            names = [h.get('name') for g in settings['hooks'][event] for h in g['hooks']]
            self.assertEqual(1, names.count('herdline-session'))
        self.assertIn('mine', [h['name'] for g in settings['hooks']['SessionStart'] for h in g['hooks']])
        shim = os.path.join(home, '.local', 'bin', 'gemini')
        self.assertTrue(os.access(shim, os.X_OK))
        self.assertEqual(bundle, open(os.path.join(home, '.herdline', 'gemini', 'bundle.path')).read().strip())
        self.assertEqual('absent', run(home, 'uninstall')['state'])
        after = tree(home)
        after.pop('.gemini/settings.json.herdline-backup')
        self.assertEqual(before, after)
        self.assertFalse(os.path.exists(os.path.join(home, '.herdline')))
        self.assertEqual('absent', run(home, 'status')['state'])

    def test_uninstall_of_an_install_that_made_the_settings_removes_them(self):
        home, _ = self.home()
        before = tree(home)
        run(home, 'install', payload())
        run(home, 'uninstall')
        self.assertEqual(before, tree(home))
        self.assertFalse(os.path.exists(os.path.join(home, '.gemini')))

    @unittest.skipUnless(shutil.which('node'), 'node is not installed')
    def test_the_launcher_runs_the_recorded_bundle(self):
        home, bundle = self.home()
        with open(bundle, 'w') as handle:
            handle.write('console.log("bundle " + process.argv[2] + " " + process.env.GEMINI_CLI_NO_RELAUNCH);\n')
        run(home, 'install', payload())
        env = {'HOME': home, 'PATH': os.environ['PATH'], 'XDG_RUNTIME_DIR': home}
        done = subprocess.run([os.path.join(home, '.local', 'bin', 'gemini'), 'hi'], capture_output=True, text=True, env=env)
        self.assertEqual(('bundle hi true\n', 0), (done.stdout, done.returncode), done.stderr)

    def test_an_edited_settings_or_stale_launcher_is_outdated(self):
        home, _ = self.home()
        run(home, 'install', payload())
        path = os.path.join(home, '.herdline', 'gemini', 'hook.js')
        os.unlink(path)
        self.assertEqual('outdated', run(home, 'status')['state'])
        self.assertEqual('installed', run(home, 'install', payload())['state'])

    def test_hooks_turned_off_by_the_user_are_disabled(self):
        home, _ = self.home(settings='{"hooksConfig": {"enabled": false}}\n')
        run(home, 'install', payload())
        self.assertEqual('disabled', run(home, 'status')['state'])

    def test_refusals_change_nothing(self):
        home, _ = self.home(version='0.70.1')
        before = tree(home)
        reply = run(home, 'install', payload())
        self.assertEqual('error', reply['state'])
        self.assertIn('0.68.0', reply['message'])
        self.assertEqual(before, tree(home))
        home, _ = self.home()
        os.makedirs(os.path.join(home, '.local', 'bin'))
        with open(os.path.join(home, '.local', 'bin', 'gemini'), 'w') as handle:
            handle.write('#!/bin/sh\n')
        before = tree(home)
        self.assertEqual('error', run(home, 'install', payload())['state'])
        self.assertEqual(before, tree(home))
        home, _ = self.home(settings='[]')
        before = tree(home)
        self.assertEqual('error', run(home, 'install', payload())['state'])
        self.assertEqual(before, tree(home))


if __name__ == '__main__':
    unittest.main()
