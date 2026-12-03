import datetime
import hashlib
import json
import pathlib
import platform
import re
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
LAB = ROOT / '.lab'
REPORTS = ROOT / 'reports'

def load(name, optional=False):
    path = LAB / (name + '-results.json')
    if optional and not path.exists():
        return None
    return json.loads(path.read_text(encoding='utf-8'))

def metric(audit, expression):
    match = re.search(expression, audit)
    return int(match[1]) if match else None

def memory_sample(snapshot):
    audit = snapshot['audit']
    return {
        'cycle': snapshot['cycle'],
        'heap_used_bytes': metric(audit, r'Heap used bytes: (\d+)'),
        'metaspace_used_bytes': metric(audit, r'Metaspace used bytes: (\d+)'),
        'live_threads': metric(audit, r'live threads: (\d+)'),
        'loaded_classes': metric(audit, r'Loaded classes: (\d+)'),
        'unloaded_classes_total': metric(audit, r'unloaded total: (\d+)'),
        'retired_loaders_retained': metric(audit, r'Retired classloaders retained: (\d+)/'),
        'retired_loaders_tracked': metric(audit, r'Retired classloaders retained: \d+/(\d+)'),
    }

def main():
    real = load('real')
    fixture = load('fixture')
    negative = load('negative')
    startup = load('startup')
    deadline = load('deadline')
    final = load('final-regression', optional=True)
    baseline = load('baseline', optional=True)
    review = load('review', optional=True) or []
    isolation = load('linux-isolation', optional=True) or []
    transport = load('transport', optional=True) or []
    attach_compatibility = load('attach-compatibility', optional=True)
    startup_public = []
    for row in startup:
        public = {key: value for key, value in row.items() if key != 'snapshots'}
        samples = row.get('snapshots', [])
        wanted = {1, 5, 10, 20, samples[-1]['cycle'] if samples else 0}
        public['memory_samples'] = [memory_sample(sample) for sample in samples if sample['cycle'] in wanted]
        startup_public.append(public)
    jar = ROOT / 'dist/proxyctl.jar'
    with zipfile.ZipFile(jar) as archive:
        identity = dict(line.split('=', 1) for line in archive.read('proxyctl-build.properties').decode().splitlines())
    summary = {
        'generated_at_utc': datetime.datetime.now(datetime.timezone.utc).isoformat(),
        'utility_sha256': hashlib.sha256(jar.read_bytes()).hexdigest() if jar.exists() else None,
        'os': platform.system(),
        'source_build_identity': identity['source-sha256'],
        'release': '0.3.0-rc.1',
        'real_plugin_reload_cycles': sum(row.get('cycles', 0) for row in real) + sum(row.get('cycles_per_plugin', 0) * len(row.get('plugins', [])) for row in startup),
        'fixture_reload_cycles': sum(row.get('cycles', 0) for row in fixture),
        'expected_failure_scenarios': len(negative) + 1,
        'expected_scenarios_passed': all(row.get('status') == 'PASS' for row in [*real, *fixture, *negative, *startup, *review, *isolation, *transport]) and deadline.get('status') == 'PASS' and (final is None or final.get('status') == 'PASS') and (attach_compatibility is None or attach_compatibility.get('status') == 'PASS'),
        'review_regressions': len(review),
        'transport_regressions': len(transport),
        'linux_isolation_regressions': len(isolation),
        'startup_status_requests': sum(row.get('pings', 0) for row in startup),
        'fixture_status_requests': sum(row.get('pings', 0) for row in fixture),
    }
    result = {
        'summary': summary,
        'real_plugins': real,
        'fixture_version_swaps': fixture,
        'failure_scenarios': negative,
        'startup_loaded_plugins': startup_public,
        'deadline': deadline,
        'final_regression': final,
        'optional_shutdown_baseline': baseline,
        'review_regressions': review,
        'linux_isolation': isolation,
        'transport_regressions': transport,
        'attach_compatibility': attach_compatibility,
        'known_issues': ['Independent review identified the BungeeCord shutdown FileHandler error as a JDK 25 StreamHandler/LogDispatcher close-versus-publish race; no ProxyCtl patch is applied to JDK or proxy logging'],
    }
    REPORTS.mkdir(exist_ok=True)
    (REPORTS / 'results.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    lines = ['# Local integration results', '', 'Generated at: ' + summary['generated_at_utc'], '', '| Proxy | Status | Reloads per plugin | Status requests |', '|---|---|---:|---:|']
    for row in startup_public:
        lines.append(f"| {row['proxy']} | {row['status']} | {row.get('cycles_per_plugin', 0)} | {row.get('pings', 0)} |")
    lines += ['', 'Main real-plugin reloads: ' + str(summary['real_plugin_reload_cycles']), '', 'Fixture reloads: ' + str(summary['fixture_reload_cycles']), '', 'Expected failure scenarios: ' + str(summary['expected_failure_scenarios']), '', 'These assertions do not establish universal crash freedom or absence of all resource leaks.', '']
    (REPORTS / 'index.md').write_text('\n'.join(lines), encoding='utf-8')
    print(json.dumps(summary, indent=2))

if __name__ == '__main__':
    main()
