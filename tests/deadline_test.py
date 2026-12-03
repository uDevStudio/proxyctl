import json
import os
import subprocess
import time
import zipfile
from smoke import JAVA, FLAGS, LAB, ROOT, ctl, start, stop

classes = LAB / 'deadline-classes'
classes.mkdir(exist_ok=True)
subprocess.run([str(JAVA.with_name('javac.exe' if os.name == 'nt' else 'javac')), '--release', '17', '-proc:none', '-cp', str(LAB / 'velocity-3.4.0.jar'), '-d', str(classes), str(ROOT / 'tests/fixtures/DeadlineVelocity.java')], check=True, creationflags=FLAGS)
plugin = LAB / 'deadline-fixture.jar'
with zipfile.ZipFile(plugin, 'w', zipfile.ZIP_DEFLATED) as jar:
    jar.write(classes / 'fixture/DeadlineVelocity.class', 'fixture/DeadlineVelocity.class')
    jar.writestr('velocity-plugin.json', json.dumps({'id': 'deadlinefixture', 'version': '1', 'main': 'fixture.DeadlineVelocity'}))
proc, work, log = start('velocity-deadline', 'velocity-3.4.0.jar', 26810)
try:
    ctl(proc, 'load', plugin)
    began = time.monotonic()
    report = ctl(proc, 'unload', 'deadlinefixture', expected=2)
    elapsed = time.monotonic() - began
    assert 58 < elapsed < 70, elapsed
    assert 'callback may still be running' in report
    time.sleep(7)
    ctl(proc, 'list')
    refusal = ctl(proc, 'load', plugin, expected=2)
    assert 'previous operation timed out' in refusal
    (LAB / 'deadline-results.json').write_text(json.dumps({'status': 'PASS', 'elapsed_seconds': elapsed, 'mutation_blocked': True}, indent=2))
finally:
    stop(proc, log, True)
