from ports import test_port
import json
import os
import pathlib
import subprocess
import time
import zipfile
from smoke import JAVA, FLAGS, LAB, ROOT, ctl, start, stop
from network import status

RESULTS = []

def scenario(name, jar, port, body, plugins=()):
    stale = LAB / ('run-' + name) / 'plugins/LibraryFixture/library.txt'
    stale.unlink(missing_ok=True)
    proc, work, log = start(name, jar, port, plugins)
    try:
        (work / 'plugins/review/events.txt').unlink(missing_ok=True)
        body(proc, work, port)
        RESULTS.append({'scenario': name, 'status': 'PASS'})
    except BaseException as error:
        RESULTS.append({'scenario': name, 'status': 'FAIL', 'error': repr(error)})
        print('FAIL', name, repr(error), flush=True)
    finally:
        stop(proc, log, name.startswith('velocity'))
        (LAB / 'review-results.json').write_text(json.dumps(RESULTS, indent=2), encoding='utf-8')

def library(proc, work, port):
    output = work / 'plugins/LibraryFixture/library.txt'
    assert output.read_text() == 'deifirev'
    ctl(proc, 'unload', 'LibraryFixture')
    ctl(proc, 'load', LAB / 'library-fixture.jar')
    for _ in range(3):
        output.unlink()
        ctl(proc, 'reload', 'LibraryFixture')
        assert output.read_text() == 'deifirev'
    ctl(proc, 'unload', 'LibraryFixture')
    ctl(proc, 'audit', '--gc')

def rapid(proc, work, port):
    velocity = (work / 'velocity.toml').exists()
    platform = 'velocity' if velocity else 'bungeecord'
    plugin_id = 'fixture' if velocity else 'Fixture'
    if velocity:
        config = work / 'velocity.toml'
        text = config.read_text()
        text = text.replace(f'bind = "127.0.0.1:{port}"', f"bind = '127.0.0.1:{port}'")
        config.write_text(text)
    ctl(proc, 'load', LAB / f'fixture-{platform}-v1.jar')
    for _ in range(7):
        ctl(proc, 'reload', plugin_id)
    result = subprocess.run([str(JAVA), '-jar', str(ROOT / 'dist/proxyctl.jar'), '000' + str(proc.pid), 'list', '--json'], text=True, capture_output=True, timeout=15, creationflags=FLAGS)
    assert result.returncode == 0, result.stdout
    assert json.loads(result.stdout)['pid'] == proc.pid
    ctl(proc, 'unload', plugin_id)
    ctl(proc, 'audit', '--gc')

def context(proc, work, port):
    ctl(proc, 'load', LAB / 'review-context.jar')
    time.sleep(.2)
    events = (work / 'plugins/review/events.txt').read_text()
    assert 'constructor daemon=false tccl=true' in events, events
    assert 'child daemon=false tccl=true' in events, events
    ctl(proc, 'unload', 'review')
    ctl(proc, 'audit', '--gc')

def tccl(proc, work, port):
    ctl(proc, 'load', LAB / 'fixture-velocity-v1.jar')
    ctl(proc, 'load', LAB / 'review-tccl.jar')
    for _ in range(15):
        status(port)
    report = ctl(proc, 'unload', 'review')
    assert 'Restored foreign executor TCCL' in report, report
    ctl(proc, 'audit', '--gc')
    assert 'fixture-v1' in json.dumps(status(port))
    ctl(proc, 'unload', 'fixture')
    ctl(proc, 'audit', '--gc')

def slow(proc, work, port):
    ctl(proc, 'load', LAB / 'review-slow.jar')
    began = time.monotonic()
    ctl(proc, 'reload', 'review', '--timeout', '8')
    assert 4 < time.monotonic() - began < 10
    ctl(proc, 'unload', 'review', '--timeout', '1', expected=2)
    began = time.monotonic()
    ctl(proc, 'list')
    ctl(proc, 'inspect', 'review')
    ctl(proc, 'audit')
    assert time.monotonic() - began < 4
    time.sleep(2)
    events = (work / 'plugins/review/events.txt').read_text()
    assert events.count('shutdown-first slow') == 2, events
    assert events.count('shutdown-second slow') == 1, events
    ctl(proc, 'load', LAB / 'fixture-velocity-v1.jar')
    ctl(proc, 'unload', 'fixture')

def cancelled_init(proc, work, port):
    ctl(proc, 'load', LAB / 'review-normal.jar')
    ctl(proc, 'reload', 'review', LAB / 'review-init-hang.jar', '--timeout', '1', expected=2)
    began = time.monotonic()
    ctl(proc, 'list')
    ctl(proc, 'inspect', 'review')
    ctl(proc, 'audit')
    assert time.monotonic() - began < 4
    time.sleep(6)
    events = (work / 'plugins/review/events.txt').read_text()
    assert events.count('shutdown-first') == 1 and events.count('shutdown-second') == 1, events
    ctl(proc, 'load', LAB / 'fixture-velocity-v1.jar')
    ctl(proc, 'unload', 'fixture')

def version(proc, work, port):
    ctl(proc, 'list')
    fake = LAB / 'mismatched-cli.jar'
    with zipfile.ZipFile(ROOT / 'dist/proxyctl.jar') as source, zipfile.ZipFile(fake, 'w', zipfile.ZIP_DEFLATED) as destination:
        for name in source.namelist():
            data = source.read(name)
            if name == 'proxyctl-build.properties':
                data = ('version=0.3.0-rc.1\nsource-sha256=' + '0' * 64 + '\n').encode()
            destination.writestr(name, data)
    result = subprocess.run([str(JAVA), '-jar', str(fake), str(proc.pid), 'list'], capture_output=True, text=True, timeout=10, creationflags=FLAGS)
    assert result.returncode == 2 and 'build mismatch' in result.stdout, result.stdout
    ctl(proc, 'list')

def legacy(proc, work, port):
    result = subprocess.run([str(JAVA), '-jar', str(LAB / 'legacy-proxyctl.jar'), str(proc.pid), 'list'], capture_output=True, text=True, timeout=15, creationflags=FLAGS)
    assert result.returncode == 0, result.stdout + result.stderr
    began = time.monotonic()
    report = ctl(proc, 'list', expected=2)
    assert 'legacy' in report and time.monotonic() - began < 5

def capacity(proc, work, port):
    ctl(proc, 'load', LAB / 'fixture-velocity-v1.jar')
    result = subprocess.run([str(JAVA), '-jar', str(LAB / 'capacity-probe.jar'), str(proc.pid), str(LAB / 'capacity-probe.jar')], capture_output=True, text=True, timeout=15, creationflags=FLAGS)
    assert result.returncode == 0, result.stdout + result.stderr
    report = ctl(proc, 'reload', 'fixture', expected=2)
    assert 'tracking limit' in report and 'no plugin was changed' in report, report
    assert 'fixture-v1' in json.dumps(status(port))
    assert 'fixture source=' in ctl(proc, 'list')

def main():
    scenario('bungee-libraries', 'bungeecord.jar', test_port(26820), library, [LAB / 'library-fixture.jar'])
    scenario('waterfall-libraries', 'waterfall-1.21.jar', test_port(26821), library, [LAB / 'library-fixture.jar'])
    for index, (name, jar) in enumerate([('velocity34', 'velocity-3.4.0.jar'), ('velocity42', 'velocity-4.2.0.jar'), ('bungee', 'bungeecord.jar'), ('waterfall', 'waterfall-1.21.jar')]):
        scenario(name + '-rapid', jar, test_port(26822) + index, rapid)
    for index, (name, body) in enumerate([('context', context), ('tccl', tccl), ('slow', slow), ('cancelled-init', cancelled_init), ('version', version), ('legacy', legacy), ('capacity', capacity)]):
        scenario('velocity-' + name, 'velocity-3.4.0.jar', test_port(26826) + index, body)
    print(json.dumps(RESULTS, indent=2), flush=True)
    if any(row['status'] != 'PASS' for row in RESULTS):
        raise SystemExit(1)

if __name__ == '__main__':
    main()
