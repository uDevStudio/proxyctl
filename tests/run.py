import argparse
import os
import pathlib
import py_compile
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]

def run(*arguments):
    print(' '.join(map(str, arguments)), flush=True)
    subprocess.run(list(map(str, arguments)), cwd=ROOT, check=True)

def main():
    parser = argparse.ArgumentParser(description='Build ProxyCtl or run its sequential local proxy integration suites')
    parser.add_argument('suite', choices=['build', 'integration'], nargs='?', default='build')
    options = parser.parse_args()
    for path in [ROOT / 'build.py', ROOT / 'release.py', *sorted((ROOT / 'tests').rglob('*.py'))]:
        py_compile.compile(str(path), doraise=True)
    run(sys.executable, ROOT / 'build.py')
    run(os.environ.get('PROXYCTL_JAVA', 'java'), '-jar', ROOT / 'dist/proxyctl.jar', 'help')
    if options.suite == 'integration':
        for stage in ['download', 'smoke', 'build_fixtures', 'real_plugins', 'fixture_tests', 'negative_tests', 'startup_online', 'deadline_test', 'final_regression', 'collect_report']:
            run(sys.executable, ROOT / 'tests' / (stage + '.py'))

if __name__ == '__main__':
    main()
