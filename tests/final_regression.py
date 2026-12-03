from ports import test_port
import json
from smoke import LAB, ctl, start, stop

proc, work, log = start('velocity-final', 'velocity-3.4.0.jar', test_port(26811), [LAB / 'minimotd-velocity.jar'])
try:
    result = json.loads(ctl(proc, 'list', '--json'))
    lines = result['report'].splitlines()
    core_line = next(index for index, value in enumerate(lines) if value.startswith('velocity source='))
    assert 'minimotd' not in lines[core_line + 1]
    ctl(proc, 'load', LAB / 'fixture-velocity-v1.jar')
    ctl(proc, 'reload', 'fixture', LAB / 'fixture-velocity-v2.jar')
    ctl(proc, 'unload', 'fixture')
    ctl(proc, 'unload', 'minimotd-velocity')
    ctl(proc, 'audit', '--gc')
    (LAB / 'final-regression-results.json').write_text(json.dumps({'status': 'PASS', 'json_output': True, 'core_command_ownership': True, 'reload_after_final_build': True}, indent=2))
finally:
    stop(proc, log, True)
