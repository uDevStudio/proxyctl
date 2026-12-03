import hashlib
import os
import pathlib
import shutil
import zipfile
import build

ROOT = pathlib.Path(__file__).resolve().parent
DIST = ROOT / 'dist'

def verify_current():
    jar = DIST / 'proxyctl.jar'
    with zipfile.ZipFile(jar) as archive:
        metadata = dict(line.split('=', 1) for line in archive.read('proxyctl-build.properties').decode().splitlines() if '=' in line)
        if archive.testzip() is not None or metadata.get('source-sha256') != build.fingerprint() or metadata.get('version') != build.VERSION:
            raise RuntimeError('The JAR does not match the current source/build inputs; run python build.py')
    return jar

def package():
    jar = verify_current()
    for name in ['README.md', 'TEST_REPORT.md', 'CHANGELOG.md', 'LICENSE', 'THIRD_PARTY_NOTICES.md']:
        shutil.copyfile(ROOT / name, DIST / name)
    (DIST / 'proxyctl.ps1').write_text("$taskJava = if ($env:PROXYCTL_JAVA) { $env:PROXYCTL_JAVA } else { 'java' }\n& $taskJava -jar (Join-Path $PSScriptRoot 'proxyctl.jar') @args\nexit $LASTEXITCODE\n", encoding='utf-8', newline='\n')
    (DIST / 'proxyctl').write_text('#!/bin/sh\nexec "${PROXYCTL_JAVA:-java}" -jar "$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)/proxyctl.jar" "$@"\n', encoding='utf-8', newline='\n')
    if os.name != 'nt':
        (DIST / 'proxyctl').chmod(0o755)
    files = [ROOT / name for name in ['.gitignore', '.gitattributes', 'build.py', 'release.py', 'README.md', 'TEST_REPORT.md', 'CHANGELOG.md', 'LICENSE', 'THIRD_PARTY_NOTICES.md']]
    files += sorted((ROOT / 'src').rglob('*.java'))
    files += sorted(path for path in (ROOT / 'tests').rglob('*') if path.is_file() and path.suffix in ('.py', '.java', '.json'))
    files += sorted(path for path in (ROOT / '.github').rglob('*.yml') if path.is_file())
    files += [jar, DIST / 'proxyctl.ps1', DIST / 'proxyctl']
    archive_path = DIST / f'proxyctl-{build.VERSION}.zip'
    temporary = archive_path.with_suffix('.zip.tmp')
    try:
        with zipfile.ZipFile(temporary, 'w', zipfile.ZIP_DEFLATED) as archive:
            for path in files:
                name = path.name if path.parent == DIST else path.relative_to(ROOT).as_posix()
                build.write_entry(archive, name, path.read_bytes(), name == 'proxyctl')
        os.replace(temporary, archive_path)
    finally:
        temporary.unlink(missing_ok=True)
    checksums = '\n'.join(hashlib.sha256(path.read_bytes()).hexdigest() + '  ' + path.name for path in [jar, archive_path]) + '\n'
    (DIST / 'SHA256SUMS').write_text(checksums, encoding='utf-8')
    print(checksums)

if __name__ == '__main__':
    package()
