# ProxyCtl 0.2.0-rc.1 validation report

Validation date: December 3, 2026. This report separates the original 0.1 campaign, the independent review, and the 0.2 regression campaign. It is not a certification of universal production safety.

## Environments and exact artifacts

| Environment | JVM | Proxy integration |
|---|---|---|
| Windows | Amazon Corretto 25.0.5.1 | Full main and review suites |
| Ubuntu 26.04 under WSL2 | OpenJDK 25.0.5.1 | Full main/review suites and root-to-nobody isolation |

Proxy JVMs used 128 MiB initial / 512 MiB maximum heap, localhost listeners, and the pinned artifacts in [tests/artifacts.json](tests/artifacts.json). JDK 25 was selected explicitly; Velocity 4.2.0 was not run on Java 21. Linux validation used a private extracted JDK rather than changing the default system JDK.

| Proxy | Build | Successfully reloaded real plugins |
|---|---|---|
| Velocity | 3.4.0 build 566 | MiniMOTD 2.2.5; Maintenance 4.3.0 |
| Velocity | 4.2.0 build 30 | MiniMOTD 2.2.5; Maintenance 5.1.1 |
| BungeeCord | Build 2111 | Maintenance 5.1.1; separate libraries fixture |
| Waterfall | 1.21 build 615 | Maintenance 5.1.1; separate libraries fixture |

NullCordX remains untested because no licensed binary was available. Other proxy builds, JVM implementations, collectors, and operating systems are not covered by this matrix.

## Main suites

The following counts apply separately to Windows and Linux.

| Suite | Count per platform |
|---|---:|
| Dynamic real-plugin reloads | 30 |
| Startup-loaded real-plugin reloads with a connected client | 120 |
| Fixture v1/v2 replacements with a connected client | 48 |
| Grouped expected refusals/failures | 20 |
| Total-deadline failure and unrelated-plugin recovery | 1 |
| Additional independent-review regressions | 13 |

Thus each platform passed 198 reloads in the main campaign and 21 main expected-failure scenarios, followed by thirteen targeted review regressions and a final binary regression. The extra review suite includes additional reloads; it is not folded into the 198-cycle headline.

The minimal Minecraft 1.8 Python backend/client remained in the play state and answered keepalive packets through the actual proxy. It was not a full Minecraft server or graphical client. Full gameplay, modern game protocols, and high player populations were not tested.

## Connected-client status traffic

| Platform | Proxy | Startup-loaded reloads | Status requests | Observed status p99, ms | Client errors |
|---|---|---:|---:|---:|---:|
| windows | velocity34 | 40 | 1671 | 24.70 | 0 |
| windows | velocity42 | 40 | 1596 | 21.70 | 0 |
| windows | bungee | 20 | 1287 | 20.10 | 0 |
| windows | waterfall | 20 | 1287 | 22.80 | 0 |
| linux | velocity34 | 40 | 1548 | 22.97 | 0 |
| linux | velocity42 | 40 | 1494 | 21.94 | 0 |
| linux | bungee | 20 | 1230 | 15.86 | 0 |
| linux | waterfall | 20 | 1216 | 13.24 | 0 |

Status traffic used two workers, approximately up to 50 requests per second in total. Measurements include local profiling and explicit GC, and are not general packet latency or production throughput guarantees. No client disconnects or status errors were observed in the successful suites.

## Review regressions

| Scenario | Demonstrated result |
|---|---|
| Waterfall and BungeeCord `libraries:` | Commons Lang is present at startup, dynamic load, and repeated reload; no missing StringUtils class |
| Seven rapid reloads on all four proxies | No fourth-reload refusal solely because old-generation GC had not run |
| Single-quoted Velocity bind | Initial discovery succeeds without a port override |
| Leading-zero PID | PID is normalized and JSON remains valid |
| Constructor and inherited thread context | Non-daemon execution and proxy-core TCCL |
| Foreign executor TCCL contamination | Foreign pool context restored; unload completes and loader collection succeeds |
| Slow shutdown handlers plus initialization | A sufficient total budget succeeds; a short total budget stops the operation without retrying lifecycle |
| Initialization that ignores interruption | Diagnostics remain available, cancelled rollback does not invoke shutdown again, and an unrelated plugin works after the callback returns |
| Changed CLI build identity | Refused before plugin work; the matching CLI still works |
| Resident legacy 0.1 agent | Explicit compatibility error rather than incompatible request dispatch or a 90-second wait |
| Full 128-entry retirement history | Refused before unload; the existing fixture remains loaded and answers status requests |

The capacity test fills the real resident history through a test-only agent and keeps those dummy loaders reachable. This helper is not bundled into the production utility.

## Linux user and namespace isolation

All three tests launched the proxy as `nobody` and controlled it from a root CLI. New plugin loading, reload, unload, and collection checks succeeded.

| Scenario | Different PID namespace | First reply, seconds | Result |
|---|---|---:|---|
| cross-user | false | 0.374 | PASS |
| private-tmp | false | 0.359 | PASS |
| pid-and-mount-namespace | true | 0.360 | PASS |

The namespace tests used a private tmpfs `/tmp`; the final case also used a separate PID namespace and proc mount. The code JAR was staged through `/proc/<host-pid>/root` with the target UID/GID. Request/reply communication used Attach/system properties, not shared temporary exchange files. These tests are in `tests/linux_isolation.py` and require root.

## Classloaders and memory

Weak references to retired loaders were checked after explicit GC in the successful series. Main and targeted successful unloads confirmed collection. Unknown or absent old-generation collection evidence is no longer treated as proof of retention. ThreadLocal references are detected and can refuse unload; arbitrary thread-local state is not cleared.

| Platform | Proxy | Heap after GC, cycle 5 to 20, MiB | Metaspace, cycle 5 to 20, MiB | Threads, cycle 5 to 20 |
|---|---|---:|---:|---:|
| windows | velocity34 | 28.81 to 28.01 | 42.22 to 42.95 | 53 to 53 |
| windows | velocity42 | 21.19 to 20.27 | 42.70 to 43.47 | 55 to 53 |
| windows | bungee | 26.30 to 26.33 | 32.18 to 32.57 | 50 to 50 |
| windows | waterfall | 27.87 to 27.91 | 35.08 to 35.45 | 48 to 48 |
| linux | velocity34 | 23.00 to 23.15 | 41.94 to 42.72 | 56 to 56 |
| linux | velocity42 | 21.36 to 21.42 | 42.38 to 43.25 | 56 to 57 |
| linux | bungee | 26.69 to 26.72 | 31.91 to 32.32 | 51 to 51 |
| linux | waterfall | 29.35 to 29.37 | 35.02 to 35.42 | 48 to 48 |

JFR, class-unload logs, VM.classloader_stats, and Native Memory Tracking were recorded locally. Some heap, Metaspace, and JIT/service-memory growth remains during warmup; these finite runs do not establish an indefinite memory plateau or absence of all resource leaks. NMT does not cover every third-party native allocation.

The earlier bStats dedicated-executor and Guice diagnostic-cache retention fixes remain covered. During this revision, lifecycle TCCL inheritance was also checked to avoid retaining the first plugin through a lazily created shared scheduler timer.

## Deadline and diagnostics behavior

The deadline fixture now ignores interruption for five seconds and is unloaded with a two-second total budget.
The windows CLI reported the deadline after 2.20 seconds; list/inspect/audit remained available, and an unrelated plugin could be changed after the executing callback returned.
The linux CLI reported the deadline after 2.14 seconds; list/inspect/audit remained available, and an unrelated plugin could be changed after the executing callback returned.

A callback that never returns can still keep the mutation serializer busy. Only its plugin ID is permanently blocked; allowing unrelated lifecycle work to race an active foreign callback is not claimed safe. The deadline bounds the controller response for lifecycle work, not the side effects or lifetime of arbitrary foreign code or native Attach/safepoint waits.

## BungeeCord shutdown logging attribution

The independent review reproduced the shutdown FileHandler error without ProxyCtl in 5 of 15 JDK 25 runs and in 0 of 15 JDK 21 runs. Those baseline counts are review evidence, not newly claimed local runs. Inspection of the installed Corretto 25 source corroborated the mechanism: StreamHandler checks loggability and formats outside the write monitor, then uses its writer without rechecking after BungeeCord can close the handler while LogDispatcher is still publishing.

The earlier report's statement that the root cause was unresolved is superseded by this attribution. ProxyCtl does not patch JDK or BungeeCord logging. A JVM/proxy shutdown can still emit that upstream error; its presence must not be described as a successful clean shutdown, and its absence does not prove general crash freedom.

## Unit, build, and packaging checks

Seven Python test groups include Java assertions for CLI argument validation, PID normalization, JSON and protocol round trips, old-GC observations, retirement capacity, expired deadlines, and platform-thread enumeration. They also cover malformed relocation input and wide constant-pool entries, selected-JDK compiler resolution, stale output exclusion, inode replacement on rebuild, embedded fingerprints, and packaging refusal for stale source.

Compilation uses a fresh directory and atomically publishes the JAR. Fixture compilation extracts the pinned bundled APIs independently of proxy startup. Packaging verifies the current source/build fingerprint and includes both PowerShell and POSIX launchers. CI now runs build/unit checks on JDK 21 and 25 plus complete JDK 25 integration on Windows and Linux, including Linux root/user/namespace tests.

## Binary provenance

Source/build identity:

```text
6bc14cd90c5d888737a0be06d746ed6c2e7bd87247d0eb39036e9c14770d0191
```

| Tested build | SHA-256 |
|---|---|
| windows native compiler | `1fda9aaa3f62d472a10598f11072a4d524176f3c5e9b611cd6d2ea9263dec355` |
| linux native compiler | `5651ccd0da683d8a0a2eec55072b04933915fd3f0a6d3fbb84a9d389efaffa98` |

The Windows-built standalone binary also passed the final load/replace/unload regression under Linux/OpenJDK 25. Different compiler distributions may produce different JAR bytes from the same source identity; per-artifact hashes identify downloads. The published CLI and an installed agent compare the source/build identity before dispatching work.

Compact evidence is in [tests/results.json](tests/results.json). Raw logs, paths, recordings, dumps, downloaded binaries, and private code-staging directories are not committed or included in release packages. The original 0.1 results remain available at the `v0.1.0-rc.1` tag.

## Remaining limits

No test here establishes safe hot-unload of every third-party plugin, complete resource ownership, an absence of all memory allocations/leaks, automatic state or database migration, or isolation equivalent to a separate process. Virtual threads, complex ThreadLocal graphs, cross-plugin references, arbitrary global registries, packet pipelines, and unlisted proxy/plugin/JVM versions remain deployment-specific qualification work. NullCordX has not been tested.

See [README.md](README.md) for operation semantics and [CHANGELOG.md](CHANGELOG.md) for the review fixes and agent upgrade requirement.
