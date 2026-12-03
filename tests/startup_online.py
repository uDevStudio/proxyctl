from ports import test_port
import json
import os
import re
import subprocess
import time
from smoke import JAVA, FLAGS, LAB, ROOT, ctl, start, stop
from network import Backend, Bot, StatusLoad, status

def main():
    results = []
    backend = Backend()
    try:
        for name, jar, port in [('velocity34', 'velocity-3.4.0.jar', test_port(26800)), ('velocity42', 'velocity-4.2.0.jar', test_port(26801)), ('bungee', 'bungeecord.jar', test_port(26802)), ('waterfall', 'waterfall-1.21.jar', test_port(26803))]:
            platform = 'velocity' if name.startswith('velocity') else 'bungeecord'
            maintenance = LAB / ('maintenance43-velocity.jar' if name == 'velocity34' else f'maintenance-{platform}.jar')
            plugins = [maintenance]
            if platform == 'velocity':
                plugins.append(LAB / 'minimotd-velocity.jar')
            proc, work, log = start(name, jar, port, plugins)
            bot = None
            traffic = None
            try:
                bot = Bot(port)
                traffic = StatusLoad(port)
                ctl(proc, 'list', '--json')
                jcmd = JAVA.with_name('jcmd.exe' if os.name == 'nt' else 'jcmd')
                def diagnostic(*args):
                    result = subprocess.run([str(jcmd), str(proc.pid), *args], capture_output=True, text=True, timeout=20, creationflags=FLAGS)
                    (work / ('jcmd-' + args[0].replace('.', '-') + '.txt')).write_text(result.stdout)
                    assert result.returncode == 0
                    return result.stdout
                diagnostic('JFR.start', 'name=reload', 'settings=profile', 'filename=reload.jfr')
                diagnostic('VM.native_memory', 'baseline')
                snapshots = []
                cycles = int(os.environ.get('PROXYCTL_REAL_CYCLES', '20'))
                for cycle in range(cycles):
                    ids = ['maintenance', 'minimotd-velocity'] if platform == 'velocity' else ['Maintenance']
                    for plugin_id in ids:
                        ctl(proc, 'reload', plugin_id, '--online')
                    audit = ctl(proc, 'audit', '--gc')
                    snapshots.append({'cycle': cycle + 1, 'audit': audit})
                    assert not bot.errors, bot.errors
                    assert status(port)['players']['online'] == 1
                for plugin_id in ids:
                    ctl(proc, 'unload', plugin_id, '--online')
                ctl(proc, 'audit', '--gc')
                diagnostic('VM.native_memory', 'summary.diff')
                diagnostic('VM.classloader_stats')
                diagnostic('JFR.stop', 'name=reload')
                traffic.close()
                assert not traffic.errors, traffic.errors
                assert not bot.errors, bot.errors
                assert traffic.successes > 300
                results.append({'proxy': name, 'status': 'PASS', 'cycles_per_plugin': cycles, 'plugins': ids, 'pings': traffic.successes, 'p99_status_ms': sorted(traffic.latencies)[int(len(traffic.latencies) * .99)], 'bot_errors': bot.errors, 'snapshots': snapshots})
            except BaseException as error:
                results.append({'proxy': name, 'status': 'FAIL', 'error': repr(error)})
            finally:
                if traffic:
                    traffic.close()
                if bot:
                    bot.close()
                time.sleep(0.5)
                stop(proc, log, name.startswith('velocity'))
                (LAB / 'startup-results.json').write_text(json.dumps(results, indent=2))
    finally:
        backend.close()
    print(json.dumps([{k: v for k, v in row.items() if k != 'snapshots'} for row in results], indent=2), flush=True)
    if any(row['status'] != 'PASS' for row in results):
        raise SystemExit(1)

if __name__ == '__main__':
    main()
