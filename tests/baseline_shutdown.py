from ports import test_port
import json
import time
from smoke import LAB, start, stop

results = []
for index in range(3):
    proc, work, log = start('bungee-baseline-' + str(index), 'bungeecord.jar', test_port(26812))
    try:
        proc.stdin.write(b'unknown-proxyctl-baseline-command\n' * 50)
        proc.stdin.flush()
        time.sleep(0.5)
    finally:
        stop(proc, log, False)
    contents = (work / 'console.log').read_text(encoding='utf-8', errors='replace')
    results.append({'run': index, 'agent_loaded': False, 'exit_code': proc.returncode, 'filehandler_error': 'because "writer" is null' in contents})
(LAB / 'baseline-results.json').write_text(json.dumps(results, indent=2))
print(json.dumps(results, indent=2), flush=True)
