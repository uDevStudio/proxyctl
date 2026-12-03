# ProxyCtl 0.3.0-rc.1 validation report

Validation date: December 3, 2026. This campaign addresses the second independent review. Local full suites passed on both platforms. CI passed the full Linux job and the Windows main integration suite, but the additional Windows/JDK 21 Unicode-argument case failed on a CP1252 host as described below. The release was published without waiting for another CI run at the operator's request. This is finite staging evidence, not certification of universal production safety.

## Environments and exact proxies

| Platform | Main runtime | Additional Attach runtime |
|---|---|---|
| Windows | Amazon Corretto 25.0.5.1 | Amazon Corretto 21.0.13.1 |
| Ubuntu 26.04 under WSL2 | OpenJDK 25.0.5.1 | OpenJDK 21 |

Proxy processes used 128 MiB initial / 512 MiB maximum heap and localhost listeners. Main integrations used JDK 25; JDK 21 was used for the separate real-Bungee Attach/path regression. Velocity 4.2.0 was not tested on JDK 21. Private Linux JDK extraction did not change the default system JDK.

| Proxy | Pinned build | Real plugins successfully reloaded |
|---|---|---|
| Velocity | 3.4.0 build 566 | MiniMOTD 2.2.5; Maintenance 4.3.0 |
| Velocity | 4.2.0 build 30 | MiniMOTD 2.2.5; Maintenance 5.1.1 |
| BungeeCord | Build 2111 | Maintenance 5.1.1; libraries fixture |
| Waterfall | 1.21 build 615 | Maintenance 5.1.1; libraries fixture |

Artifact URLs and hashes are pinned in [tests/artifacts.json](tests/artifacts.json). NullCordX remains untested because no licensed binary was available.

## Main campaign

Each platform completed 30 dynamic real-plugin reloads, 120 startup-loaded real-plugin reloads with a connected client, and 48 fixture version swaps: **198 main successful reloads per platform**. Each also passed 21 main expected-refusal/failure scenarios, 13 first-review regression groups, six second-review transport groups, and the final binary regression. Additional targeted reloads are separate from the 198-cycle headline.

The connected peer was a minimal Python Minecraft 1.8 backend/client that entered play state and answered keepalives through the actual proxy. It was not a full Minecraft server or graphical client; full gameplay, modern protocols, and high player populations were not tested.

| Platform | Proxy | Startup-loaded reloads | Status requests | Status p99, ms | Client errors |
|---|---|---:|---:|---:|---:|
| windows | velocity34 | 40 | 1422 | 32.24 | 0 |
| windows | velocity42 | 40 | 1348 | 30.13 | 0 |
| windows | bungee | 20 | 1170 | 25.45 | 0 |
| windows | waterfall | 20 | 1174 | 26.67 | 0 |
| linux | velocity34 | 40 | 1308 | 28.48 | 0 |
| linux | velocity42 | 40 | 1232 | 28.54 | 0 |
| linux | bungee | 20 | 1052 | 25.50 | 0 |
| linux | waterfall | 20 | 1140 | 28.86 | 0 |

Status traffic used two workers, approximately up to 50 requests/second total. Timing includes local profiling and explicit GC, and is not a general production latency guarantee. Independent local runs used different fixed-port offsets to avoid Windows/WSL localhost-forwarding conflicts.

## Second-review regressions

| Review issue | Demonstrated behavior |
|---|---|
| Recurring Attach/JPLIS allocation | First installation uses loadAgent; ordinary list/inspect/load/reload/unload requests use the local channel. The 1000-operation stress below exercises the actual Main entry point and Attach session creation, not only direct socket messages. |
| Attach argument length and Unicode expansion | Commands use bounded binary UTF-8 frames. An 8000-character Cyrillic field succeeds; an actual long Cyrillic plugin path loads/reloads on BungeeCord under JDK 21 on both platforms. Only a fixed build hash is passed at bootstrap. |
| Natural ZGC major-cycle false refusal | Three reloads, timer-triggered ZGC major collections, then four further reloads succeed. The test asserts a Major Collection (Timer) in the GC log. Natural counters do not trigger a suspicion refusal. |
| Cross-user implicit reload uses old staged JAR | Root-only original files alternate v1/v2 in all three Linux isolation cases. Every candidate hash matches the current original; old directories disappear after successful loader closure. |
| Deleted staged agent | Linux tests delete the actual agent JAR, then continue list/load/reload/unload without reinstallation. Windows reports its open-file protection and verifies continued commands after the deletion attempt. |
| Staged plugin copies accumulate | Live copies are retained. Duplicate/refused candidates, failed-constructor copies, and successfully closed loaders leave no stage directory in targeted tests. Root isolation ends with zero active/pending plugin stages. Incomplete cleanup intentionally preserves its copy. |
| Repeated JDK warnings | Without EnableDynamicAgentLoading, five separate CLI commands produce exactly one dynamic-agent warning, during initial installation. |

The authentication group also rejects an incorrect capability, build mismatch, negative/oversized frames, and incomplete authentication after its absolute deadline, then proves the channel still responds. The capability is absent from ordinary system properties and the standard JMX Runtime system-properties view; only private Attach agent properties carry it. This is portable capability authentication over loopback, not Linux SO_PEERCRED.

## Windows launcher encoding limitation

The local Windows/JDK 21 Cyrillic-path test passed with the host's Cyrillic ANSI code page. The additional English Windows CI host uses CP1252: its JDK 21 launcher replaced Cyrillic command-line characters with question marks before ProxyCtl parsed them. ProxyCtl returned InvalidPathException before attachment or plugin mutation. The main Windows JDK 25 integration and all Linux checks passed; the complete CI workflow is therefore not claimed green.

The initial failure to print that path from Python was separately fixed by using UTF-8 for test output. The remaining failure is the launcher argument conversion. Use an ASCII replacement path on affected Windows systems. The socket supports UTF-8, but it cannot repair a string corrupted before entry into Main. These results do not qualify arbitrary Windows code pages, scripts, or launchers. CI evidence: [run 47165298782](https://github.com/uDevStudio/proxyctl/actions/runs/47165298782).

## Native-memory stress

| Platform | Measured operations after 100 warmup operations | NMT Internal before, bytes | After, bytes | Delta, bytes |
|---|---:|---:|---:|---:|
| windows | 1000 | 1585396 | 1597247 | +11851 |
| linux | 1000 | 1559569 | 1567295 | +7726 |

These are repeated invocations of the real CLI Main method in one controller JVM, each creating/detaching its own Attach session; target behavior follows the normal command path. Native Memory Tracking measured the target JVM. The regression rejects more than 256 KiB growth in its Internal category over the measured batch, enough to distinguish the reviewed roughly 3.3 MB recurring-agent growth. This is not a zero-allocation claim or an indefinite native-memory plateau. NMT does not cover every third-party native allocation.

## Linux cross-user and namespace isolation

| Scenario | Different PID namespace | First reply, seconds | Original versions checked | Stage directories after unload |
|---|---|---:|---:|---:|
| cross-user | false | 0.441 | 6 | 0 |
| private-tmp | false | 0.366 | 6 | 0 |
| pid-and-mount-namespace | true | 0.338 | 6 | 0 |

All cases controlled a nobody-owned proxy from a root CLI. The latter two used private tmpfs /tmp; the last also separated PID and mount namespaces. All deleted the installed agent file before further plugin commands, checked six original-file versions (one load plus five reloads), unloaded, and verified cleanup. The local channel shared the network namespace. A separate network namespace is not covered; run the controller in the target loopback namespace.

## Classloader, lifecycle, and deadline coverage

The original review regressions still pass: Waterfall/Bungee libraries, seven rapid reloads on four proxies, literal TOML bind, normalized PID/JSON, non-daemon/core-TCCL inheritance, foreign executor TCCL restoration, slow callbacks, cancellation without repeated shutdown, diagnostics during ignored interruption, unrelated-plugin recovery, mismatched and legacy agent refusal, and the actual full 128-entry retirement history refusing before unload.

Weak retired loaders collected after explicit GC in successful series. Natural GC counters are informational. Only an explicit audit probe with observed collection evidence can classify preexisting live entries as LIVE_AFTER_REQUESTED_GC; surviving a probe is still not proof of a permanent leak. Normal mutations do not force GC. The capacity guard remains independent of collector inference. ThreadLocal handling detects retention; it does not clear arbitrary values.

| Platform | Deadline response, seconds | Diagnostics during blocked callback | Unrelated plugin after callback returns |
|---|---:|---|---|
| windows | 2.17 | PASS | PASS |
| linux | 2.15 | PASS | PASS |

A callback that ignores interruption can still keep the mutation serializer occupied. Its plugin ID is blocked after timeout; a proxy restart remains necessary if it never returns. The total deadline bounds lifecycle waiting, not arbitrary foreign side effects or native Attach/safepoint delays.

## Build, CI, packaging, and provenance

Seven Python unit groups include Java assertions for arguments/PIDs, JSON and framed Unicode messages, malformed frames, explicit-probe epochs, history capacity, deadlines, thread enumeration, relocation, compiler choice, fresh class output, atomic JAR replacement, fingerprints, and packaging freshness. CI runs build/unit checks on JDK 21/25 and full JDK 25 integrations on Windows/Linux, Linux root/namespace tests, and an additional JDK 21 real-Bungee path test. Compact CI reports are retained as workflow artifacts.

Source/build identity:

```text
220a9c24c30ed6495ca5b54d32513bc1145bad2005006cfd250effa447dcf4b7
```

| Tested artifact | SHA-256 |
|---|---|
| windows native compiler | `95890361cfff04e8f34eb34013ba09001a51a6cd64c56c25eb599ea1495c0076` |
| linux native compiler | `1b49282fd5fd02b8c13da4176bc6ef38ca88990af5b1ec0af07b10eb99a7b5d9` |

The published Windows-built JAR is also checked with the final load/replace/unload regression under Linux. Different compiler distributions can produce different bytes with the same source identity. The CLI and resident agent compare that identity before work. Packaging verifies the identity and ships PowerShell/POSIX launchers and SHA256SUMS.

Compact evidence is in [tests/results.json](tests/results.json). Personal paths, credentials, downloaded binaries, raw logs, JFR recordings, dumps, and private staging directories are excluded from Git and release packages. Earlier campaigns remain available at their release tags.

## Known upstream issue and remaining limits

The independent review reproduced the BungeeCord shutdown FileHandler error without ProxyCtl in 5/15 JDK 25 runs and 0/15 JDK 21 runs. Those are review counts, not newly claimed runs here. JDK source inspection corroborated the StreamHandler/LogDispatcher close-versus-publish race. ProxyCtl does not patch JVM or proxy logging.

HotSpot agent-property internals, proxy reflection fields, and the exact listed JVM/proxy/plugin builds define the demonstrated scope. The tests do not establish universal hot-unload, complete resource ownership, isolation of untrusted Java, zero allocations/leaks, safety exceeding Rust, database/session migration, high-load behavior, arbitrary virtual-thread/ThreadLocal/global-registry cleanup, or NullCordX compatibility. See [README.md](README.md) for precise operating and trust boundaries. Upgrading a resident 0.1/0.2 agent requires one planned restart; matching-build plugin operations remain restart-free.
