from ports import test_port
import json
import os
import pathlib
import re
import subprocess
import sys
import time
from smoke import JAVA, FLAGS, LAB, ROOT, ctl, start, stop

RESULTS = []
CLASSES = LAB / 'transport-test-classes'


def probe(proc, mode, *arguments):
    result = subprocess.run([str(JAVA), '-cp', str(ROOT / 'dist/proxyctl.jar') + os.pathsep + str(CLASSES), 'dev.proxyctl.TransportChecks', str(proc.pid), mode, *map(str, arguments)], capture_output=True, text=True, timeout=180, creationflags=FLAGS, encoding='utf-8', errors='replace')
    assert result.returncode == 0, result.stdout + result.stderr
    print(result.stdout.strip(), flush=True)
    return result.stdout.strip()


def internal(proc):
    result = subprocess.run([str(JAVA.with_name('jcmd.exe' if os.name == 'nt' else 'jcmd')), str(proc.pid), 'VM.native_memory', 'summary', 'scale=1'], capture_output=True, text=True, check=True, timeout=15, creationflags=FLAGS)
    match = re.search(r'-\s+Internal \(reserved=(\d+), committed=(\d+)\)', result.stdout)
    assert match, result.stdout
    return int(match[2])


def scenario(name, body, jvm_options=(), dynamic_agents=True):
    proc, work, log = start('velocity-transport-' + name, 'velocity-3.4.0.jar', test_port(26860), jvm_options=jvm_options, dynamic_agents=dynamic_agents)
    try:
        details = body(proc, work)
        RESULTS.append({'scenario': name, 'status': 'PASS', **(details or {})})
    except BaseException as error:
        RESULTS.append({'scenario': name, 'status': 'FAIL', 'error': repr(error)})
        print('FAIL', name, repr(error), flush=True)
    finally:
        stop(proc, log, True)
        (LAB / 'transport-results.json').write_text(json.dumps(RESULTS, indent=2), encoding='utf-8')


def memory(proc, work):
    probe(proc, 'repeat', 100)
    before = internal(proc)
    began = time.monotonic()
    probe(proc, 'repeat', 1000)
    after = internal(proc)
    elapsed = time.monotonic() - began
    assert after - before < 256 * 1024, (before, after)
    return {'operations_after_warmup': 1000, 'internal_native_bytes_before': before, 'internal_native_bytes_after': after, 'seconds': elapsed}


def warning(proc, work):
    for _ in range(5):
        ctl(proc, 'list')
    text = (work / 'console.log').read_text(encoding='utf-8')
    count = text.count('A Java agent has been loaded dynamically')
    assert count == 1, count
    return {'operations': 5, 'dynamic_agent_warning_count': count}


def zgc(proc, work):
    ctl(proc, 'load', LAB / 'fixture-velocity-v1.jar')
    for _ in range(3):
        ctl(proc, 'reload', 'fixture')
    time.sleep(2)
    for _ in range(4):
        ctl(proc, 'reload', 'fixture')
    assert 'Major Collection (Timer)' in (work / 'zgc.log').read_text(encoding='utf-8')
    ctl(proc, 'unload', 'fixture')
    ctl(proc, 'audit', '--gc')


def main():
    CLASSES.mkdir(exist_ok=True)
    compiler = JAVA.with_name('javac.exe' if os.name == 'nt' else 'javac')
    subprocess.run([str(compiler), '--release', '17', '-cp', str(ROOT / 'dist/proxyctl.jar'), '-d', str(CLASSES), str(ROOT / 'tests/java/dev/proxyctl/TransportChecks.java')], check=True, creationflags=FLAGS)
    scenario('security', lambda proc, work: probe(proc, 'security') and None)
    scenario('native-memory', memory)
    scenario('warnings', warning, dynamic_agents=False)
    scenario('staging', lambda proc, work: probe(proc, 'staging', work / 'source', LAB / 'fixture-velocity-v1.jar', LAB / 'fixture-velocity-v2.jar', LAB / 'fixture-velocity-constructor-failure.jar') and None)
    scenario('agent-deletion', lambda proc, work: probe(proc, 'delete-agent', LAB / 'fixture-velocity-v1.jar') and None)
    scenario('zgc', zgc, jvm_options=('-XX:+UseZGC', '-XX:ZCollectionInterval=1', '-Xlog:gc=info:file=zgc.log'))
    print(json.dumps(RESULTS, indent=2), flush=True)
    if any(row['status'] != 'PASS' for row in RESULTS):
        raise SystemExit(1)


if __name__ == '__main__':
    main()
