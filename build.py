import hashlib
import pathlib
import struct
import subprocess
import urllib.request
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent
BUILD = ROOT / 'build'
BUILD.mkdir(exist_ok=True)
ASM = BUILD / 'asm-9.9.jar'
if not ASM.exists():
    with urllib.request.urlopen('https://repo.maven.apache.org/maven2/org/ow2/asm/asm/9.9/asm-9.9.jar', timeout=60) as response:
        ASM.write_bytes(response.read())
actual = hashlib.sha256(ASM.read_bytes()).hexdigest()
if actual != '03d99a74ad1ee5c71334ef67437f4ef4fe3488caa7c96d8645abc73c8e2017d4':
    raise SystemExit('ASM checksum mismatch')
classes = BUILD / 'classes'
classes.mkdir(exist_ok=True)
sources = sorted(str(p) for p in (ROOT / 'src').rglob('*.java'))
subprocess.run(['javac', '--release', '17', '-encoding', 'UTF-8', '-cp', str(ASM), '-d', str(classes), *sources], check=True)

def relocate(data):
    count = struct.unpack_from('>H', data, 8)[0]
    result = bytearray(data[:10])
    position = 10
    index = 1
    sizes = {3: 4, 4: 4, 5: 8, 6: 8, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4, 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
    while index < count:
        tag = data[position]
        result.append(tag)
        position += 1
        if tag == 1:
            length = struct.unpack_from('>H', data, position)[0]
            value = data[position + 2:position + 2 + length].replace(b'org/objectweb/asm', b'dev/proxyctl/shaded/asm').replace(b'org.objectweb.asm', b'dev.proxyctl.shaded.asm')
            result.extend(struct.pack('>H', len(value)))
            result.extend(value)
            position += 2 + length
        else:
            length = sizes[tag]
            result.extend(data[position:position + length])
            position += length
        index += 2 if tag in (5, 6) else 1
    result.extend(data[position:])
    return result

dist = ROOT / 'dist'
dist.mkdir(exist_ok=True)
manifest = 'Manifest-Version: 1.0\nMain-Class: dev.proxyctl.Main\nAgent-Class: dev.proxyctl.Agent\nCan-Retransform-Classes: true\nImplementation-Version: 0.1.0\n\n'
with zipfile.ZipFile(dist / 'proxyctl.jar', 'w', zipfile.ZIP_DEFLATED) as jar:
    def write(name, data):
        info = zipfile.ZipInfo(name, date_time=(2026, 12, 3, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = 0o644 << 16
        jar.writestr(info, data)
    write('META-INF/MANIFEST.MF', manifest)
    write('META-INF/LICENSE', (ROOT / 'LICENSE').read_bytes())
    for path in sorted(classes.rglob('*.class')):
        write(path.relative_to(classes).as_posix(), relocate(path.read_bytes()))
    with zipfile.ZipFile(ASM) as asm:
        for name in sorted(asm.namelist()):
            if name.startswith('org/objectweb/asm/') and name.endswith('.class'):
                write(name.replace('org/objectweb/asm/', 'dev/proxyctl/shaded/asm/'), relocate(asm.read(name)))
        write('META-INF/licenses/asm.txt', (ROOT / 'THIRD_PARTY_NOTICES.md').read_bytes())
print(dist / 'proxyctl.jar')
