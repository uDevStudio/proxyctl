from ports import test_port
import json
import os
import re
import socket
import subprocess
import time
from smoke import JAVA, FLAGS, LAB, ROOT, ctl, start, stop
from network import Backend, Bot, StatusLoad, status

def state(proc, work):
    path = work / 'plugins' / ('fixture' if (work / 'velocity.toml').exists() else 'Fixture') / 'state.txt'
    if path.exists():
        path.unlink()
    proc.stdin.write(b'fixture\n')
    proc.stdin.flush()
    end = time.time() + 5
    while time.time() < end:
        if path.exists():
            value = path.read_text()
            if ':port=' in value:
                return value
        time.sleep(0.02)
    raise AssertionError('Plugin command did not produce state')

def main():
    results = []
    backend = Backend()
    try:
        for name, jar, port in [('velocity34', 'velocity-3.4.0.jar', test_port(26800)), ('velocity42', 'velocity-4.2.0.jar', test_port(26801)), ('bungee', 'bungeecord.jar', test_port(26802)), ('waterfall', 'waterfall-1.21.jar', test_port(26803))]:
            proc, work, log = start(name, jar, port)
            bot = None
            traffic = None
            try:
                platform = 'velocity' if name.startswith('velocity') else 'bungeecord'
                plugin_id = 'fixture' if platform == 'velocity' else 'Fixture'
                v1 = LAB / f'fixture-{platform}-v1.jar'
                v2 = LAB / f'fixture-{platform}-v2.jar'
                ctl(proc, 'load', v1)
                assert 'fixture-v1' in json.dumps(status(port)), 'Ping handler not active'
                first = state(proc, work)
                assert int(re.search(r'ticks=(\d+)', first)[1]) > 0
                resource_port = int(first.split(':port=')[1])
                bot = Bot(port)
                assert status(port)['players']['online'] == 1
                ctl(proc, 'unload', plugin_id, expected=2)
                traffic = StatusLoad(port)
                cycles = int(os.environ.get('PROXYCTL_CYCLES', '12'))
                for cycle in range(cycles):
                    version = 'v2' if cycle % 2 == 0 else 'v1'
                    ctl(proc, 'reload', plugin_id, v2 if version == 'v2' else v1, '--online')
                    assert 'fixture-' + version in json.dumps(status(port))
                    assert state(proc, work).startswith(version + ':')
                    ctl(proc, 'audit', '--gc')
                    assert not bot.errors, bot.errors
                ctl(proc, 'unload', plugin_id, '--online')
                ctl(proc, 'audit', '--gc')
                assert 'fixture-v' not in json.dumps(status(port))
                with socket.socket() as test_socket:
                    assert test_socket.connect_ex(('127.0.0.1', resource_port)) != 0
                report = ctl(proc, 'list')
                assert plugin_id + ' source=' not in report
                assert not bot.errors, bot.errors
                traffic.close()
                assert traffic.successes > 100
                assert not traffic.errors, traffic.errors
                results.append({'proxy': name, 'status': 'PASS', 'cycles': cycles, 'online_players': 1, 'pings': traffic.successes, 'p99_status_ms': sorted(traffic.latencies)[int(len(traffic.latencies) * .99)]})
            except BaseException as error:
                results.append({'proxy': name, 'status': 'FAIL', 'error': repr(error)})
                print('FAIL', name, repr(error), flush=True)
            finally:
                if traffic:
                    traffic.close()
                if bot:
                    bot.close()
                stop(proc, log, name.startswith('velocity'))
                (LAB / 'fixture-results.json').write_text(json.dumps(results, indent=2))
    finally:
        backend.close()
    print(json.dumps(results, indent=2), flush=True)
    if any(row['status'] != 'PASS' for row in results):
        raise SystemExit(1)

if __name__ == '__main__':
    main()
