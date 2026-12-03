import hashlib
import os
import pathlib
import shutil
import struct
import subprocess
import tempfile
import urllib.request
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent
VERSION = '0.3.0-rc.1'
ASM_SHA256 = '03d99a74ad1ee5c71334ef67437f4ef4fe3488caa7c96d8645abc73c8e2017d4'

def fingerprint(root=ROOT):
    digest = hashlib.sha256()
    files = [root / name for name in ['build.py', 'LICENSE', 'THIRD_PARTY_NOTICES.md']]
    files += sorted((root / 'src').rglob('*.java'))
    for path in files:
        digest.update(path.relative_to(root).as_posix().encode() + b'\0' + path.read_bytes() + b'\0')
    return digest.hexdigest()

def javac():
    configured = os.environ.get('PROXYCTL_JAVA')
    if configured:
        java = pathlib.Path(shutil.which(configured) or configured).resolve()
        compiler = java.with_name('javac.exe' if os.name == 'nt' else 'javac')
        if not compiler.is_file():
            raise RuntimeError('PROXYCTL_JAVA must point to a full JDK with an adjacent javac')
        return str(compiler)
    compiler = shutil.which('javac')
    if not compiler:
        raise RuntimeError('A full JDK is required; set PROXYCTL_JAVA or add javac to PATH')
    return compiler

def relocate(data):
    if len(data) < 10 or data[:4] != b'\xca\xfe\xba\xbe':
        raise ValueError('Invalid class file')
    count = struct.unpack_from('>H', data, 8)[0]
    result = bytearray(data[:10])
    position = 10
    index = 1
    sizes = {3: 4, 4: 4, 5: 8, 6: 8, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4, 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
    while index < count:
        if position >= len(data):
            raise ValueError('Truncated constant pool')
        tag = data[position]
        result.append(tag)
        position += 1
        if tag == 1:
            if position + 2 > len(data):
                raise ValueError('Truncated UTF-8 length')
            length = struct.unpack_from('>H', data, position)[0]
            if position + 2 + length > len(data):
                raise ValueError('Truncated UTF-8 constant')
            value = data[position + 2:position + 2 + length].replace(b'org/objectweb/asm', b'dev/proxyctl/shaded/asm').replace(b'org.objectweb.asm', b'dev.proxyctl.shaded.asm')
            if len(value) > 65535:
                raise ValueError('Relocated UTF-8 constant exceeds classfile limit')
            result.extend(struct.pack('>H', len(value)))
            result.extend(value)
            position += 2 + length
        else:
            if tag not in sizes or position + sizes[tag] > len(data):
                raise ValueError('Invalid constant-pool entry')
            result.extend(data[position:position + sizes[tag]])
            position += sizes[tag]
        index += 2 if tag in (5, 6) else 1
    result.extend(data[position:])
    return result

def write_entry(archive, name, data, executable=False):
    info = zipfile.ZipInfo(name, date_time=(2026, 12, 3, 0, 0, 0))
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = (0o755 if executable else 0o644) << 16
    archive.writestr(info, data)

def build():
    directory = ROOT / 'build'
    directory.mkdir(exist_ok=True)
    asm_path = directory / 'asm-9.9.jar'
    if not asm_path.exists():
        with urllib.request.urlopen('https://repo.maven.apache.org/maven2/org/ow2/asm/asm/9.9/asm-9.9.jar', timeout=60) as response:
            data = response.read()
        if hashlib.sha256(data).hexdigest() != ASM_SHA256:
            raise RuntimeError('ASM checksum mismatch')
        asm_path.write_bytes(data)
    if hashlib.sha256(asm_path.read_bytes()).hexdigest() != ASM_SHA256:
        raise RuntimeError('ASM checksum mismatch')
    dist = ROOT / 'dist'
    dist.mkdir(exist_ok=True)
    descriptor, temporary_name = tempfile.mkstemp(prefix='proxyctl-', suffix='.jar.tmp', dir=dist)
    os.close(descriptor)
    temporary = pathlib.Path(temporary_name)
    try:
        with tempfile.TemporaryDirectory(prefix='classes-', dir=directory) as classes_name:
            classes = pathlib.Path(classes_name)
            sources = sorted(str(path) for path in (ROOT / 'src').rglob('*.java'))
            subprocess.run([javac(), '--release', '17', '-encoding', 'UTF-8', '-cp', str(asm_path), '-d', str(classes), *sources], check=True)
            with zipfile.ZipFile(temporary, 'w', zipfile.ZIP_DEFLATED) as archive:
                manifest = f'Manifest-Version: 1.0\nMain-Class: dev.proxyctl.Main\nAgent-Class: dev.proxyctl.Bootstrap\nCan-Retransform-Classes: true\nImplementation-Version: {VERSION}\n\n'
                write_entry(archive, 'META-INF/MANIFEST.MF', manifest)
                write_entry(archive, 'META-INF/LICENSE', (ROOT / 'LICENSE').read_bytes())
                write_entry(archive, 'proxyctl-build.properties', f'version={VERSION}\nsource-sha256={fingerprint()}\n')
                for path in sorted(classes.rglob('*.class')):
                    write_entry(archive, path.relative_to(classes).as_posix(), relocate(path.read_bytes()))
                with zipfile.ZipFile(asm_path) as asm:
                    for name in sorted(asm.namelist()):
                        if name.startswith('org/objectweb/asm/') and name.endswith('.class'):
                            write_entry(archive, name.replace('org/objectweb/asm/', 'dev/proxyctl/shaded/asm/'), relocate(asm.read(name)))
                write_entry(archive, 'META-INF/licenses/asm.txt', (ROOT / 'THIRD_PARTY_NOTICES.md').read_bytes())
        os.replace(temporary, dist / 'proxyctl.jar')
    finally:
        temporary.unlink(missing_ok=True)
    print(dist / 'proxyctl.jar')

if __name__ == '__main__':
    build()
