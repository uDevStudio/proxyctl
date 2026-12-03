import hashlib
import pathlib
import shutil
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent
DIST = ROOT / 'dist'
DIST.mkdir(exist_ok=True)
for name in ['README.md', 'TEST_REPORT.md', 'LICENSE', 'THIRD_PARTY_NOTICES.md']:
    shutil.copyfile(ROOT / name, DIST / name)
(DIST / 'proxyctl.ps1').write_text("& java -jar (Join-Path $PSScriptRoot 'proxyctl.jar') @args\nexit $LASTEXITCODE\n")
files = [ROOT / name for name in ['.gitignore', '.gitattributes', 'build.py', 'release.py', 'README.md', 'TEST_REPORT.md', 'LICENSE', 'THIRD_PARTY_NOTICES.md']]
files += sorted((ROOT / 'src').rglob('*.java'))
files += sorted(path for path in (ROOT / 'tests').rglob('*') if path.is_file() and path.suffix in ('.py', '.java', '.json'))
files += sorted(path for path in (ROOT / '.github').rglob('*.yml') if path.is_file())
files += [DIST / 'proxyctl.jar', DIST / 'proxyctl.ps1']
archive = DIST / 'proxyctl-0.1.0-rc.zip'
with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED) as output:
    for path in files:
        name = path.name if path.parent == DIST else path.relative_to(ROOT).as_posix()
        info = zipfile.ZipInfo(name, date_time=(2026, 12, 3, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = 0o644 << 16
        output.writestr(info, path.read_bytes())
checksums = '\n'.join(hashlib.sha256(path.read_bytes()).hexdigest() + '  ' + path.name for path in [DIST / 'proxyctl.jar', archive]) + '\n'
(DIST / 'SHA256SUMS').write_text(checksums)
print(checksums)
