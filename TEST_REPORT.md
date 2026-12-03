# ProxyCtl validation report

This report records the local integration campaign performed on December 3, 2026. It is a historical result for the specified artifacts and environment, not a certification of universal production safety.

## Environment and artifacts

- Operating system: Windows.
- JVM: Amazon Corretto 25.0.5.1.
- Proxy JVM heap: 128 MiB initial, 512 MiB maximum.
- Diagnostic configuration: dynamic agents enabled, Native Memory Tracking in summary mode, and class-unload logging.
- Network exposure: localhost only.
- Traffic peers: a minimal Minecraft 1.8 protocol backend and client implemented in Python.
- Workload: one connected play-state client, keepalive exchange, plugin activity, and two concurrent status-request workers.

| Proxy | Tested build | Successfully reloaded plugins |
|---|---|---|
| Velocity | 3.4.0 build 566 | MiniMOTD 2.2.5; Maintenance 4.3.0 |
| Velocity | 4.2.0 build 30 | MiniMOTD 2.2.5; Maintenance 5.1.1 |
| BungeeCord | Build 2111, commit `55e1b0b` | Maintenance 5.1.1 |
| Waterfall | 1.21 build 615 | Maintenance 5.1.1 |

The exact URLs and SHA-256 values are pinned in [tests/artifacts.json](tests/artifacts.json). NullCordX was not tested because no licensed binary was available. Other builds, Linux integration behavior, full Minecraft-server gameplay, and current-generation game protocols were not part of this campaign.

## Test suites and counts

| Suite | Coverage | Successful reloads or expected failure scenarios |
|---|---|---:|
| Dynamic loading of real plugins | Six proxy/plugin combinations, five reloads each, initially no connected player | 30 reloads |
| Plugins loaded by the proxy at startup | Same six combinations, twenty reloads each, one connected client | 120 reloads |
| Fixture version replacement | Four proxies, twelve v1/v2 replacements each, one connected client | 48 reloads |
| Failure handling | Five scenario groups on each of four proxies | 20 expected failure/refusal scenarios |
| Operation deadline | Shutdown callback deliberately ignoring interruption | 1 expected timeout scenario |

The main campaign therefore completed **198 successful reloads** and **21 expected failure/refusal scenarios**. A separate final regression also exercised loading, replacement, unloading, JSON output, command ownership, and collection after the final build. It is not included in the 198-cycle total.

Success means the suite's assertions passed. It does not mean every proxy API, every memory allocation, every possible object root, or every third-party plugin behavior was covered.

Compact results and measurements are available in [tests/results.json](tests/results.json). Raw captures are intentionally excluded from Git and release packages.

## Connected-client results

In both the fixture and startup-loaded suites, the protocol client remained in the play state through the real proxy and answered keepalive packets. It was checked for disconnect errors after reloads. The backend was a small protocol peer, not a full Minecraft server.

| Proxy | Startup-loaded plugin reloads | Successful status requests | Observed status p99, ms | Client errors |
|---|---:|---:|---:|---:|
| Velocity 3.4.0 | 40 | 1,532 | 26.62 | 0 |
| Velocity 4.2.0 | 40 | 1,375 | 27.19 | 0 |
| BungeeCord | 20 | 1,183 | 23.51 | 0 |
| Waterfall | 20 | 1,126 | 20.83 | 0 |

The startup-loaded suite completed 5,216 successful status requests. The fixture suite completed another 3,103. The workers targeted approximately up to 50 requests per second in total. No status-request errors or client disconnects were observed in the successful recorded suites.

These are local status round-trip measurements with profiling and explicit GC enabled. They are not general Minecraft packet-latency measurements, a throughput limit, or a production performance guarantee.

## Fixture resource coverage

The fixture plugins exercised:

- Command registration, aliases, command execution, and version-specific output.
- Ping listeners and version-specific MOTD changes.
- A plugin-defined event type on Velocity.
- Proxy scheduler tasks and independently created scheduled executors.
- A raw plugin-owned platform thread.
- A localhost server socket, output file, and direct byte buffer.
- Velocity lifecycle handlers returning asynchronous continuations.
- Constructor, initialization, shutdown, and thread-cleanup failure paths.

Assertions checked that the replacement version became observable, scheduled activity ran, the original socket was closed, listeners disappeared after unloading, retired loaders were collected, and the connected protocol client remained connected.

This coverage represents selected resource categories, not a claim that the fixtures cover most of every proxy's API surface.

## Classloader and memory observations

After successful reloads, weak references to retired plugin classloaders were checked after two explicit GC requests. Collection was confirmed for tracked retired loaders in the successful series, including final unloads. The final regression reported zero retained loaders among its three tracked retirements.

JFR recordings, `VM.classloader_stats`, class-unload logs, and Native Memory Tracking baseline/diff captures were collected locally. Their raw files are excluded from the public repository because they are unnecessary for building and can contain environment or application data.

| Proxy | Heap after GC, cycle 5 to 20, MiB | Metaspace, cycle 5 to 20, MiB | Live threads, cycle 5 to 20 |
|---|---:|---:|---:|
| Velocity 3.4.0 | 27.59 to 27.64 | 41.90 to 42.62 | 54 to 54 |
| Velocity 4.2.0 | 22.08 to 22.14 | 42.43 to 43.18 | 54 to 54 |
| BungeeCord | 25.97 to 26.00 | 32.05 to 32.40 | 51 to 51 |
| Waterfall | 27.52 to 27.56 | 34.91 to 35.22 | 49 to 49 |

The snapshots show some growth in heap, Metaspace, and JVM service/JIT structures during warmup. They do not prove an indefinitely flat memory plateau or the absence of all native, direct-buffer, registry, or other resource leaks. Native Memory Tracking does not cover every allocation performed by third-party native code.

### Retention discovered during development

Two concrete retention paths were identified with heap dumps and addressed:

1. **bStats dedicated scheduler.** A scheduled executor remained alive after normal plugin registration cleanup. Its thread factory was loaded by the plugin classloader, keeping that loader reachable. Cleanup now shuts down identifiable dedicated executors with that ownership characteristic, disables execution of delayed/periodic scheduled work after shutdown, and waits for termination.
2. **Guice error-rendering cache.** Formatting a failed-constructor exception populated `StackTraceElements.lineNumbersCache`. A soft-value reference to line-number metadata retained the plugin class. After rendering such errors, cleanup invalidates only diagnostic-cache entries associated with already retired loaders.

These fixes cover the observed implementations and ownership patterns. They are not generic solutions for every executor, cache, or object graph.

## Expected failure behavior

Each proxy ran five grouped scenarios:

| Scenario group | Expected result |
|---|---|
| Preflight conflicts | Refuse missing dependencies, duplicate plugin IDs, and unloading with a loaded dependent; preserve observable behavior of the existing plugin. |
| Constructor failure | Report failure, attempt available cleanup, avoid reporting a loaded plugin, and block subsequent mutation of that ID. |
| Initialization failure | Report the callback failure, clean known resources, and block subsequent mutation of that ID. |
| Shutdown failure | Report incomplete cleanup and refuse another reload. |
| Leaked plugin thread | Detect the remaining owned thread, refuse successful unload, and block another mutation. |

A separate callback ignored interruption for 65 seconds. The CLI returned its watchdog error after **60.27 seconds**. After that callback returned, a later mutation was refused because the process had experienced an operation timeout. No unsafe forced thread termination was used.

Protected LuckPerms 5.5.71 and ViaVersion JAR candidates were refused before instance construction. Successful hot reload of those plugins is not claimed.

Maintenance 5.1.1 failed to construct on Velocity 3.4.0 because of an Adventure API mismatch. Maintenance 4.3.0 was used for that proxy's successful test series. ProxyCtl cannot repair an incompatible third-party JAR.

## Unresolved BungeeCord shutdown issue

During final shutdown of a BungeeCord test process, an error was observed in the asynchronous logging path:

```text
java.lang.NullPointerException: Cannot invoke "java.io.Writer.write(String)" because "writer" is null
    at java.logging/java.util.logging.StreamHandler.publish(StreamHandler.java:222)
    at java.logging/java.util.logging.FileHandler.publish(FileHandler.java:743)
    at java.logging/java.util.logging.Logger.log(Logger.java:962)
    at net.md_5.bungee.log.BungeeLogger.doLog(BungeeLogger.java:49)
    at net.md_5.bungee.log.LogDispatcher.run(LogDispatcher.java:33)
```

It appeared after the normal shutdown messages. The JVM exited with code 0. It was not observed during the reload loops. Three shorter baseline runs without ProxyCtl did not reproduce it.

The root cause has not been established. It cannot be claimed to be independent of ProxyCtl, and the build should not be described as having passed every shutdown condition without an error. The optional `tests/baseline_shutdown.py` script preserves the baseline diagnostic setup for further investigation.

## Build verification and provenance

The final tested utility JAR before publication preparation had SHA-256:

```text
4d9353b213622f6d61b890074c18f1f68c689ca106ce9bda5313391e1b910894
```

Repeated builds with the same compiler and inputs produced that same hash. The full proxy smoke test and a final load/replace/unload regression passed after that build. The hash identifies the historical tested binary; hashes for subsequently packaged builds belong to their generated `dist/SHA256SUMS` files.

Publication preparation translates and organizes documentation, sanitizes result summaries, and improves the test/build packaging workflow. It does not silently expand the compatibility or safety claims of the historical integration campaign.

## Remaining qualification work

Before a production deployment, qualify the exact proxy build, JVM, plugin versions, dependency graph, configuration, workload, and operational recovery process. Important untested areas include:

- NullCordX and unlisted proxy/JVM versions.
- Linux and other operating systems at the integration level.
- Large player populations, long-duration soak tests, full gameplay, and modern game protocols.
- Virtual threads, complex `ThreadLocal` containers, third-party global registries, and cross-plugin references.
- Shared Netty pipelines, packet registries, and other resources without a reliable owner identity.
- Long-lived asynchronous event chains that already captured a handler before unregistering it.
- State transfer, persistent-data migration, and recovery after partial external side effects.

Transparent hot unload inside a shared JVM does not provide process isolation. No guarantee of universal crash freedom, zero allocations, zero leaks, or stronger memory safety than a language/runtime can be derived from this campaign.
