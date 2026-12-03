from ports import test_port
import json
import shutil
import subprocess
from smoke import JAVA, LAB, ctl, start, stop


def main():
    directory = LAB / 'long-path' / ('\u043f' * 32)
    directory.mkdir(parents=True, exist_ok=True)
    source = directory / ('\u0436' * 80 + '.jar')
    shutil.copyfile(LAB / 'fixture-bungeecord-v1.jar', source)
    legacy_lower_bound = 4 * ((sum(1 if ord(character) < 128 else 6 for character in str(source)) + 128 + 2) // 3)
    assert legacy_lower_bound > 1024
    proc, work, log = start('bungee-attach-compatibility', 'bungeecord.jar', test_port(26861))
    try:
        ctl(proc, 'load', source)
        ctl(proc, 'reload', 'Fixture', LAB / 'fixture-bungeecord-v2.jar')
        ctl(proc, 'unload', 'Fixture')
        ctl(proc, 'audit', '--gc')
        result = {'status': 'PASS', 'unicode_path_characters': len(str(source)), 'unicode_path_utf8_bytes': len(str(source).encode('utf-8')), 'actual_proxy': 'BungeeCord 2111', 'legacy_attach_argument_lower_bound_bytes': legacy_lower_bound, 'jvm_version': subprocess.run([str(JAVA), '-version'], capture_output=True, text=True, check=True).stderr.splitlines()[0]}
        (LAB / 'attach-compatibility-results.json').write_text(json.dumps(result, indent=2), encoding='utf-8')
        print(json.dumps(result), flush=True)
    finally:
        stop(proc, log, False)


if __name__ == '__main__':
    main()
