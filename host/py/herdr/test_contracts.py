import json
import os
import re
import unittest

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', '..')


def constants():
    with open(os.path.join(ROOT, 'contracts', 'constants.json'), encoding='utf-8') as handle:
        return json.load(handle)


def files_of(script):
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), script), encoding='utf-8') as handle:
        match = re.search(r'^FILES = \((.*?)\)$', handle.read(), re.S | re.M)
    return re.findall(r"'([^']+)'", match.group(1))


class HookFiles(unittest.TestCase):
    def test_installers_stage_the_contracts_files_in_its_order(self):
        for script in ('install_omp_runtime.py', 'omp_discovery.py'):
            self.assertEqual(files_of(script), constants()['hook_files'], script)

    def test_every_staged_file_exists_in_the_hook_folder(self):
        for name in constants()['hook_files']:
            self.assertTrue(os.path.isfile(os.path.join(ROOT, 'host', 'omp', name)), name)

    def test_generated_constants_are_current(self):
        import subprocess
        import sys
        subprocess.run([sys.executable, os.path.join(ROOT, 'contracts', 'generate.py'), '--check'], check=True)


if __name__ == '__main__':
    unittest.main()
