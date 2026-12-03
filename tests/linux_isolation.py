from ports import test_port
import hashlib
import json
import os
import pathlib
import pwd
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import traceback
import zipfile
from smoke import JAVA, LAB, ROOT

def descendants(parent):
    result = [parent]
    for pid in list(result):
        path = pathlib.Path(f'/proc/{pid}/task/{pid}/children')
        try:
            children = [int(value) for value in path.read_text().split()]
        except OSError:
            children = []
        for child in children:
            if child not in result:
                result.extend(descendants(child))
    return result

def java_pid(parent, jar):
    for pid in descendants(parent):
        try:
            if pathlib.Path(f'/proc/{pid}/comm').read_text().strip() == 'java' and str(jar).encode() in pathlib.Path(f'/proc/{pid}/cmdline').read_bytes():
                return pid
        except OSError:
            pass
    return None

def main():
    if sys.platform != 'linux' or os.geteuid() != 0:
        raise SystemExit('Run this Linux isolation suite as root with a full JDK 25; it launches only test JVMs as nobody')
    nobody = pwd.getpwnam('nobody')
    results = []
    with tempfile.TemporaryDirectory(prefix='proxyctl-isolation-', dir='/var/tmp') as temporary:
        base = pathlib.Path(temporary)
        base.chmod(0o755)
        jdk = base / 'jdk'
        shutil.copytree(JAVA.resolve().parent.parent, jdk, symlinks=False, ignore=shutil.ignore_patterns('src.zip'))
        java = jdk / 'bin/java'
        jar = base / 'velocity.jar'
        shutil.copyfile(LAB / 'velocity-3.4.0.jar', jar)
        jar.chmod(0o644)
        for index, (name, private_tmp, namespace) in enumerate([('cross-user', False, False), ('private-tmp', True, False), ('pid-and-mount-namespace', True, True)]):
            work = base / name
            work.mkdir(mode=0o755)
            os.chown(work, nobody.pw_uid, nobody.pw_gid)
            port = test_port(26850) + index
            with zipfile.ZipFile(jar) as archive:
                config = archive.read('default-velocity.toml').decode()
            config = re.sub(r'(?m)^bind\s*=.*', f'bind = "127.0.0.1:{port}"', config)
            config = re.sub(r'(?m)^online-mode\s*=.*', 'online-mode = false', config)
            config = re.sub(r'(?m)^player-info-forwarding-mode\s*=.*', 'player-info-forwarding-mode = "NONE"', config)
            config_path = work / 'velocity.toml'
            config_path.write_text(config, encoding='utf-8')
            os.chown(config_path, nobody.pw_uid, nobody.pw_gid)
            log = open(work / 'console.log', 'w')
            entry = base / ('entry-' + name + '.py')
            arguments = [str(java), '-Xms128m', '-Xmx512m', '-XX:+EnableDynamicAgentLoading', '-Djava.io.tmpdir=/tmp', '-Dterminal.jline=false', '-Dterminal.ansi=false', '-jar', str(jar)]
            code = 'import os,pathlib,subprocess\n'
            if private_tmp:
                code += "subprocess.run(['mount','-t','tmpfs','-o','mode=1777,size=64m','tmpfs','/tmp'],check=True)\n"
            code += f"pathlib.Path({str(base / ('pid-' + name))!r}).write_text(str(os.getpid()))\n"
            code += f'os.setgroups([])\nos.setgid({nobody.pw_gid})\nos.setuid({nobody.pw_uid})\n'
            code += f'os.execv({str(java)!r},{arguments!r})\n'
            entry.write_text(code, encoding='utf-8')
            command = [sys.executable, str(entry)]
            if private_tmp:
                command = ['unshare', '--mount', '--fork', *(['--pid', '--mount-proc'] if namespace else []), *command]
            process = subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT)
            target = None
            try:
                until = time.monotonic() + 40
                while time.monotonic() < until:
                    if process.poll() is not None:
                        raise RuntimeError((work / 'console.log').read_text(errors='replace'))
                    target = java_pid(process.pid, jar)
                    if target:
                        try:
                            with socket.create_connection(('127.0.0.1', port), .2):
                                break
                        except OSError:
                            pass
                    time.sleep(.1)
                else:
                    raise TimeoutError('Isolated proxy failed to bind')
                def ctl(*args):
                    reply = subprocess.run([str(JAVA), '-jar', str(ROOT / 'dist/proxyctl.jar'), str(target), *map(str, args)], capture_output=True, text=True, timeout=20)
                    if reply.returncode != 0:
                        raise AssertionError(reply.stdout + reply.stderr)
                    return reply.stdout
                started = time.monotonic()
                ctl('list')
                ack_elapsed = time.monotonic() - started
                metadata = subprocess.run([str(JAVA.with_name('jcmd')), str(target), 'VM.system_properties'], capture_output=True, text=True, check=True, timeout=15).stdout
                agent_path = re.search(r'(?m)^dev\.proxyctl\.agent\.path=(.+)$', metadata)[1]
                target_root = pathlib.Path(f'/proc/{target}/root')
                (target_root / agent_path.lstrip('/')).unlink()
                ctl('list')
                source_directory = base / ('source-' + name)
                source_directory.mkdir(mode=0o700)
                source = source_directory / 'current.jar'
                stages = []
                for version in [1, 2, 1, 2, 1, 2]:
                    shutil.copyfile(LAB / f'fixture-velocity-v{version}.jar', source)
                    report = ctl('load', source) if not stages else ctl('reload', 'fixture')
                    assert hashlib.sha256(source.read_bytes()).hexdigest() in report, report
                    path = re.findall(r'(?m)(?:LOADED )?fixture source=(.+?) loader=', report)[-1]
                    stages.append(target_root / path.lstrip('/'))
                    assert stages[-1].exists(), 'Current staged JAR disappeared'
                    assert all(not old.parent.exists() for old in stages[:-1]), 'Retired staging directory remains'
                ctl('unload', 'fixture')
                assert all(not stage.parent.exists() for stage in stages)
                assert 'active=0 pending-cleanup=0' in ctl('audit', '--gc')
                inside = int((base / ('pid-' + name)).read_text())
                if namespace:
                    assert inside != target
                results.append({'scenario': name, 'status': 'PASS', 'controller_uid': 0, 'target_user': 'nobody', 'different_pid_namespace': namespace, 'first_reply_seconds': ack_elapsed, 'origin_version_swaps': 6, 'staged_plugin_directories_after_unload': 0, 'commands_after_agent_deletion': True})
            except BaseException as error:
                traceback.print_exc()
                results.append({'scenario': name, 'status': 'FAIL', 'error': repr(error)})
            finally:
                if process.poll() is None:
                    try:
                        process.stdin.write(b'shutdown\n'); process.stdin.flush(); process.wait(timeout=15)
                    except (OSError, subprocess.TimeoutExpired):
                        if target and java_pid(process.pid, jar) == target:
                            os.kill(target, 9)
                        process.kill(); process.wait()
                log.close()
    (LAB / 'linux-isolation-results.json').write_text(json.dumps(results, indent=2), encoding='utf-8')
    print(json.dumps(results, indent=2), flush=True)
    if any(row['status'] != 'PASS' for row in results):
        raise SystemExit(1)

if __name__ == '__main__':
    main()
