from ports import test_port
import json
import time
from smoke import LAB, ctl, start, stop
from network import status

def main():
    results = []
    proxies = [('velocity34', 'velocity-3.4.0.jar', test_port(26800)), ('velocity42', 'velocity-4.2.0.jar', test_port(26801)), ('bungee', 'bungeecord.jar', test_port(26802)), ('waterfall', 'waterfall-1.21.jar', test_port(26803))]
    for name, jar, port in proxies:
        platform = 'velocity' if name.startswith('velocity') else 'bungeecord'
        plugin_id = 'fixture' if platform == 'velocity' else 'Fixture'
        dependent_id = 'fixturedependent' if platform == 'velocity' else 'FixtureDependent'
        for scenario in ['preflight', 'constructor-failure', 'initialize-failure', 'shutdown-failure', 'thread-leak']:
            proc, work, log = start(name, jar, port)
            try:
                if scenario == 'preflight':
                    ctl(proc, 'load', LAB / f'fixture-dependent-{platform}.jar', expected=2)
                    ctl(proc, 'load', LAB / f'fixture-{platform}-v1.jar')
                    ctl(proc, 'load', LAB / f'fixture-{platform}-v1.jar', expected=2)
                    ctl(proc, 'load', LAB / f'fixture-dependent-{platform}.jar')
                    refusal = ctl(proc, 'unload', plugin_id, expected=2)
                    assert 'dependent plugin' in refusal
                    assert 'fixture-v1' in json.dumps(status(port))
                    ctl(proc, 'unload', dependent_id)
                    ctl(proc, 'unload', plugin_id)
                    ctl(proc, 'audit', '--gc')
                elif scenario in ['constructor-failure', 'initialize-failure']:
                    failure = ctl(proc, 'load', LAB / f'fixture-{platform}-{scenario}.jar', expected=2)
                    assert 'Load failed' in failure
                    state = ctl(proc, 'list')
                    assert plugin_id + ' source=' not in state
                    ctl(proc, 'load', LAB / f'fixture-{platform}-v1.jar', expected=2)
                    ctl(proc, 'audit', '--gc')
                else:
                    ctl(proc, 'load', LAB / f'fixture-{platform}-{scenario}.jar')
                    failure = ctl(proc, 'unload', plugin_id, '--timeout', '1', expected=2)
                    assert 'cleanup incomplete' in failure or 'deadline exceeded' in failure
                    refusal = ctl(proc, 'reload', plugin_id, expected=2)
                    assert 'blocked' in refusal
                    status(port)
                results.append({'proxy': name, 'scenario': scenario, 'status': 'PASS'})
            except BaseException as error:
                results.append({'proxy': name, 'scenario': scenario, 'status': 'FAIL', 'error': repr(error)})
            finally:
                stop(proc, log, name.startswith('velocity'))
                (LAB / 'negative-results.json').write_text(json.dumps(results, indent=2))
    print(json.dumps(results, indent=2), flush=True)
    if any(row['status'] != 'PASS' for row in results):
        raise SystemExit(1)

if __name__ == '__main__':
    main()
