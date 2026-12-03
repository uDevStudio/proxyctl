import concurrent.futures
import hashlib
import json
import pathlib
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
LAB = ROOT / '.lab'
LAB.mkdir(exist_ok=True)

def fetch(artifact):
    path = LAB / artifact['file']
    if path.exists() and hashlib.sha256(path.read_bytes()).hexdigest() == artifact['sha256']:
        return path.name + ' verified'
    request = urllib.request.Request(artifact['url'], headers={'User-Agent': 'ProxyCtl/0.1 (local compatibility tests)'})
    with urllib.request.urlopen(request, timeout=90) as response:
        data = response.read()
    if hashlib.sha256(data).hexdigest() != artifact['sha256']:
        raise ValueError('Checksum mismatch: ' + path.name)
    temporary = path.with_suffix('.download')
    temporary.write_bytes(data)
    temporary.replace(path)
    return path.name + ' downloaded and verified'

if __name__ == '__main__':
    artifacts = json.loads((ROOT / 'tests/artifacts.json').read_text())
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as executor:
        for result in executor.map(fetch, artifacts):
            print(result, flush=True)
