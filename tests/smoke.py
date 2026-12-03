from ports import test_port
import json
import os
import pathlib
import re
import shutil
import socket
import subprocess
import sys
import time
import zipfile

for stream in (sys.stdout, sys.stderr):
    if hasattr(stream, 'reconfigure'):
        stream.reconfigure(encoding='utf-8', errors='backslashreplace')

ROOT = pathlib.Path(__file__).resolve().parents[1]
LAB = ROOT / '.lab'
JAVA_PATH = os.environ.get('PROXYCTL_JAVA') or shutil.which('java')
if not JAVA_PATH:
    raise RuntimeError('Set PROXYCTL_JAVA to a full JDK Java executable or add a JDK to PATH')
JAVA = pathlib.Path(JAVA_PATH)
FLAGS = subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0

def prepare(name, jar, port):
    work = LAB / ('run-' + name)
    work.mkdir(exist_ok=True)
    (work / 'plugins').mkdir(exist_ok=True)
    if name.startswith('velocity'):
        with zipfile.ZipFile(LAB / jar) as archive:
            config = archive.read('default-velocity.toml').decode()
        config = re.sub(r'(?m)^bind\s*=.*', f'bind = "127.0.0.1:{port}"', config)
        config = re.sub(r'(?m)^online-mode\s*=.*', 'online-mode = false', config)
        config = re.sub(r'(?m)^player-info-forwarding-mode\s*=.*', 'player-info-forwarding-mode = "NONE"', config)
        config = re.sub(r'(?m)^lobby\s*=.*', f'lobby = "127.0.0.1:{test_port(26999)}"', config)
        (work / 'velocity.toml').write_text(config)
    else:
        (work / 'config.yml').write_text(f'''online_mode: false
ip_forward: false
player_limit: -1
log_pings: false
connection_throttle: -1
servers:
  lobby:
    address: 127.0.0.1:{test_port(26999)}
    restricted: false
    motd: Test
listeners:
  - host: 127.0.0.1:{port}
    query_enabled: false
    query_port: {port}
    motd: ProxyCtl Lab
    max_players: 100
    tab_list: GLOBAL_PING
    priorities:
      - lobby
    force_default_server: true
    forced_hosts: {{}}
    bind_local_address: false
    ping_passthrough: false
    proxy_protocol: false
    tab_size: 60
''')
        (work / 'modules.yml').write_text('version: 2\nmodules: []\n')
    return work

def ctl(proc, *args, expected=0):
    command = [str(JAVA), '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-jar', str(ROOT / 'dist/proxyctl.jar'), str(proc.pid), *map(str, args)]
    result = subprocess.run(command, capture_output=True, encoding='utf-8', errors='replace', timeout=100, creationflags=FLAGS)
    print('CTL', args, result.returncode, result.stdout, result.stderr, flush=True)
    if result.returncode != expected:
        raise AssertionError(f'Unexpected return code {result.returncode} for {args}')
    return result.stdout

def start(name, jar, port, plugins=(), jvm_options=(), dynamic_agents=True):
    work = prepare(name, jar, port)
    for path in (work / 'plugins').glob('*.jar'):
        path.unlink()
    for plugin in plugins:
        shutil.copyfile(plugin, work / 'plugins' / plugin.name)
    log = open(work / 'console.log', 'w', encoding='utf-8')
    proc = subprocess.Popen([str(JAVA), '-Xms128m',  '-Xmx512m', *(['-XX:+EnableDynamicAgentLoading'] if dynamic_agents else []), *jvm_options, '-XX:NativeMemoryTracking=summary', '-Xlog:class+unload=info:file=class-unload.log', '-Dterminal.jline=false', '-Dterminal.ansi=false', '-jar', str(LAB / jar)], cwd=work, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT, creationflags=FLAGS)
    try:
        end = time.time() + 70
        while time.time() < end:
            if proc.poll() is not None:
                raise RuntimeError((work / 'console.log').read_text(encoding='utf-8'))
            try:
                with socket.create_connection(('127.0.0.1', port), 0.3):
                    return proc, work, log
            except OSError:
                time.sleep(0.2)
        raise TimeoutError((work / 'console.log').read_text(encoding='utf-8'))
    except BaseException:
        proc.kill()
        proc.wait()
        log.close()
        raise

def stop(proc, log, velocity):
    if proc.poll() is None:
        try:
            proc.stdin.write(b'shutdown\n' if velocity else b'end\n')
            proc.stdin.flush()
            proc.wait(timeout=20)
        except (OSError, subprocess.TimeoutExpired):
            proc.kill()
            proc.wait()
    log.close()

def main():
    for name, jar, port in [('velocity34', 'velocity-3.4.0.jar', test_port(26800)), ('velocity42', 'velocity-4.2.0.jar', test_port(26801)), ('bungee', 'bungeecord.jar', test_port(26802)), ('waterfall', 'waterfall-1.21.jar', test_port(26803))]:
        proc, work, log = start(name, jar, port)
        try:
            print('STARTED', name, proc.pid, flush=True)
            ctl(proc, 'list')
            ctl(proc, 'audit', '--gc')
        finally:
            stop(proc, log, name.startswith('velocity'))

if __name__ == '__main__':
    main()
