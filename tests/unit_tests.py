import hashlib
import importlib.util
import json
import os
import pathlib
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import build
import release

class BuildChecks(unittest.TestCase):
    def test_build_replaces_inode_and_ignores_stale_classes(self):
        stale = ROOT / 'build/classes/DeletedClass.class'
        stale.parent.mkdir(exist_ok=True)
        stale.write_bytes(b'stale compile output')
        artifact = ROOT / 'dist/proxyctl.jar'
        previous = artifact.stat().st_ino
        build.build()
        if previous:
            self.assertNotEqual(previous, artifact.stat().st_ino)
        with zipfile.ZipFile(artifact) as jar:
            self.assertNotIn('DeletedClass.class', jar.namelist())
    def test_constant_pool_relocation_and_wide_entries(self):
        text = b'Lorg/objectweb/asm/ClassReader;'
        header = b'\xca\xfe\xba\xbe' + struct.pack('>HHH', 0, 61, 4)
        data = header + b'\x05' + bytes(8) + b'\x01' + struct.pack('>H', len(text)) + text + b'END'
        result = build.relocate(data)
        self.assertIn(b'Ldev/proxyctl/shaded/asm/ClassReader;', result)
        self.assertTrue(result.endswith(b'END'))
        for malformed in [b'', b'not a class', header, header + b'\xff']:
            with self.assertRaises((ValueError, struct.error)):
                build.relocate(malformed)

    def test_metadata_matches_sources_and_has_no_stale_classes(self):
        with zipfile.ZipFile(ROOT / 'dist/proxyctl.jar') as jar:
            metadata = dict(line.split('=', 1) for line in jar.read('proxyctl-build.properties').decode().splitlines())
            self.assertEqual(metadata['source-sha256'], build.fingerprint())
            self.assertNotIn('DeletedClass.class', jar.namelist())
        release.verify_current()

    def test_javac_uses_selected_jdk(self):
        configured = os.environ.get('PROXYCTL_JAVA')
        if configured:
            self.assertEqual(pathlib.Path(build.javac()).parent, pathlib.Path(configured).resolve().parent)

    def test_release_refuses_stale_build(self):
        original = build.fingerprint
        try:
            build.fingerprint = lambda: '0' * 64
            with self.assertRaisesRegex(RuntimeError, 'does not match'):
                release.verify_current()
        finally:
            build.fingerprint = original

    def test_release_launchers_use_lf_and_executable_archive_mode(self):
        release.package()
        self.assertNotIn(b'\r', (ROOT / 'dist/proxyctl').read_bytes())
        with zipfile.ZipFile(ROOT / 'dist' / f'proxyctl-{build.VERSION}.zip') as archive:
            self.assertEqual((archive.getinfo('proxyctl').external_attr >> 16) & 0o777, 0o755)

    def test_java_argument_protocol_and_gc_checks(self):
        java = os.environ.get('PROXYCTL_JAVA', 'java')
        with tempfile.TemporaryDirectory(dir=ROOT / 'build', prefix='unit-') as directory:
            subprocess.run([build.javac(), '--release', '17', '-cp', str(ROOT / 'dist/proxyctl.jar'), '-d', directory, str(ROOT / 'tests/java/dev/proxyctl/UnitChecks.java')], check=True)
            result = subprocess.run([java, '-cp', str(ROOT / 'dist/proxyctl.jar') + os.pathsep + directory, 'dev.proxyctl.UnitChecks'], capture_output=True, text=True, check=True)
            self.assertEqual(json.loads(result.stdout)['json'], 'text\n"\\\x01\u20ac')
        for command in [['000123', 'typo'], ['1', 'list', 'a', 'b'], ['0', 'list'], ['1', 'list', '--timeout', '601']]:
            result = subprocess.run([java, '-jar', str(ROOT / 'dist/proxyctl.jar'), *command, '--json'], capture_output=True, text=True)
            self.assertEqual(result.returncode, 2)
            self.assertEqual(json.loads(result.stdout)['status'], 'ERROR')
            self.assertNotIn('AttachNotSupported', result.stdout)

if __name__ == '__main__':
    unittest.main()
