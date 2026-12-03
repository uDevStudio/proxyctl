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
            dependencies = LAB / 'bungee-compile-dependencies'
            dependencies.mkdir(exist_ok=True)
            with zipfile.ZipFile(cp) as bundled:
                for name in bundled.namelist():
                    if name.startswith('META-INF/libraries/') and name.endswith('.jar'):
                        (dependencies / pathlib.PurePosixPath(name).name).write_bytes(bundled.read(name))
            api_jars = list(dependencies.glob('*.jar'))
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
    review_classes = LAB / 'review-classes'
    review_classes.mkdir(exist_ok=True)
    compiler = str(JAVA.with_name('javac.exe' if os.name == 'nt' else 'javac'))
    subprocess.run([compiler, '--release', '17', '-proc:none', '-cp', str(LAB / 'velocity-3.4.0.jar'), '-d', str(review_classes), str(ROOT / 'tests/fixtures/ReviewVelocity.java')], check=True, creationflags=FLAGS)
    for mode in ['normal', 'context', 'tccl', 'slow', 'init-hang']:
        with zipfile.ZipFile(LAB / f'review-{mode}.jar', 'w', zipfile.ZIP_DEFLATED) as jar:
            for file in review_classes.rglob('*.class'):
                jar.write(file, file.relative_to(review_classes).as_posix())
            jar.writestr('review.properties', 'mode=' + mode + '\n')
            jar.writestr('velocity-plugin.json', json.dumps({'id': 'review', 'version': '1', 'main': 'fixture.ReviewVelocity'}))
    library_classes = LAB / 'library-classes'
    library_classes.mkdir(exist_ok=True)
    library_cp = os.pathsep.join(map(str, [LAB / 'bungeecord.jar', LAB / 'commons-lang3.jar', *api_jars]))
    subprocess.run([compiler, '--release', '17', '-proc:none', '-cp', library_cp, '-d', str(library_classes), str(ROOT / 'tests/fixtures/LibraryBungee.java')], check=True, creationflags=FLAGS)
    with zipfile.ZipFile(LAB / 'library-fixture.jar', 'w', zipfile.ZIP_DEFLATED) as jar:
        for file in library_classes.rglob('*.class'):
            jar.write(file, file.relative_to(library_classes).as_posix())
        jar.writestr('bungee.yml', 'name: LibraryFixture\nmain: fixture.LibraryBungee\nversion: 1\nlibraries: [org.apache.commons:commons-lang3:3.17.0]\n')
    probe_classes = LAB / 'capacity-probe-classes'
    probe_classes.mkdir(exist_ok=True)
    subprocess.run([compiler, '--release', '17', '-d', str(probe_classes), str(ROOT / 'tests/fixtures/CapacityProbe.java')], check=True, creationflags=FLAGS)
    with zipfile.ZipFile(LAB / 'capacity-probe.jar', 'w', zipfile.ZIP_DEFLATED) as jar:
        jar.writestr('META-INF/MANIFEST.MF', 'Manifest-Version: 1.0\nMain-Class: fixture.CapacityProbe\nAgent-Class: fixture.CapacityProbe\n\n')
        for file in probe_classes.rglob('*.class'):
            jar.write(file, file.relative_to(probe_classes).as_posix())
    print('Fixtures built independently from downloaded bundles')

if __name__ == '__main__':
    build()
