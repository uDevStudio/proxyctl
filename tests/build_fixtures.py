import json
import os
import pathlib
import subprocess
import zipfile
from smoke import JAVA, LAB, ROOT, FLAGS

def build():
    for platform, source, cp in [('velocity', 'FixtureVelocity', LAB / 'velocity-3.4.0.jar'), ('bungeecord', 'FixtureBungee', LAB / 'bungeecord.jar')]:
        classes = LAB / ('fixture-classes-' + platform)
        classes.mkdir(exist_ok=True)
        command = [str(JAVA.with_name('javac.exe' if JAVA.suffix == '.exe' else 'javac')), '--release', '17', '-proc:none', '-cp', str(cp), '-d', str(classes), str(ROOT / 'tests/fixtures' / (source + '.java'))]
        if platform == 'bungeecord':
            api_jars = list((LAB / 'run-bungee/bundler/libraries').rglob('*.jar'))
            command[command.index('-cp') + 1] = os.pathsep.join(map(str, [cp, *api_jars]))
        command.append(str(ROOT / 'tests/fixtures' / ('DependentVelocity.java' if platform == 'velocity' else 'DependentBungee.java')))
        subprocess.run(command, check=True, creationflags=FLAGS)
        variants = [('v1', 'normal'), ('v2', 'normal'), ('v1', 'constructor-failure'), ('v1', 'initialize-failure'), ('v1', 'shutdown-failure'), ('v1', 'thread-leak')]
        for version, mode in variants:
            suffix = version if mode == 'normal' else mode
            path = LAB / f'fixture-{platform}-{suffix}.jar'
            with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as jar:
                for file in classes.rglob('*.class'):
                    jar.write(file, file.relative_to(classes).as_posix())
                jar.writestr('fixture.properties', f'version={version}\nmode={mode}\n')
                if platform == 'velocity':
                    jar.writestr('velocity-plugin.json', json.dumps({'id': 'fixture', 'name': 'Fixture', 'version': version, 'main': 'fixture.FixtureVelocity', 'authors': ['ProxyCtl tests'], 'dependencies': []}))
                else:
                    jar.writestr('bungee.yml', f'name: Fixture\nmain: fixture.FixtureBungee\nversion: {version}\nauthor: ProxyCtl tests\n')
        with zipfile.ZipFile(LAB / f'fixture-dependent-{platform}.jar', 'w', zipfile.ZIP_DEFLATED) as jar:
            for file in classes.rglob('*.class'):
                jar.write(file, file.relative_to(classes).as_posix())
            jar.writestr('fixture.properties', 'version=dependent\nmode=normal\n')
            if platform == 'velocity':
                jar.writestr('velocity-plugin.json', json.dumps({'id': 'fixturedependent', 'name': 'Dependent', 'version': '1', 'main': 'fixture.DependentVelocity', 'dependencies': [{'id': 'fixture', 'optional': False}]}))
            else:
                jar.writestr('bungee.yml', 'name: FixtureDependent\nmain: fixture.DependentBungee\nversion: 1\ndepends: [Fixture]\n')
    print('Fixtures built')

if __name__ == '__main__':
    build()
