from ports import test_port
import json
import pathlib
import time
from smoke import LAB, ROOT, ctl, start, stop

def main():
    results = []
    for name, jar, port in [('velocity34', 'velocity-3.4.0.jar', test_port(26800)), ('velocity42', 'velocity-4.2.0.jar', test_port(26801)), ('bungee', 'bungeecord.jar', test_port(26802)), ('waterfall', 'waterfall-1.21.jar', test_port(26803))]:
        proc, work, log = start(name, jar, port)
        try:
            platform = 'velocity' if name.startswith('velocity') else 'bungeecord'
            for plugin, plugin_id in ([('minimotd', 'minimotd-velocity'), ('maintenance', 'maintenance')] if platform == 'velocity' else [('maintenance', 'Maintenance')]):
                path = LAB / (plugin + '-' + platform + '.jar')
                if name == 'velocity34' and plugin == 'maintenance':
                    path = LAB / 'maintenance43-velocity.jar'
                try:
                    ctl(proc, 'load', path)
                    time.sleep(1)
                    ctl(proc, 'inspect', plugin_id)
                    for cycle in range(5):
                        ctl(proc, 'reload', plugin_id)
                        ctl(proc, 'audit', '--gc')
                    ctl(proc, 'unload', plugin_id)
                    ctl(proc, 'audit', '--gc')
                    results.append({'proxy': name, 'plugin': plugin, 'status': 'PASS', 'cycles': 5})
                except Exception as error:
                    results.append({'proxy': name, 'plugin': plugin, 'status': 'FAIL', 'error': str(error)})
            for plugin in ['luckperms', 'viaversion']:
                ctl(proc, 'load', LAB / (plugin + '-' + platform + '.jar'), expected=2)
        finally:
            stop(proc, log, name.startswith('velocity'))
            (LAB / 'real-results.json').write_text(json.dumps(results, indent=2))
    print(json.dumps(results, indent=2), flush=True)
    if any(row['status'] != 'PASS' for row in results):
        raise SystemExit(1)

if __name__ == '__main__':
    main()
