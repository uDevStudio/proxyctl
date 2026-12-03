# Changelog

## 0.3.0-rc.1 - December 3, 2026

This release addresses the second independent review. The resident protocol changes again; restart a proxy once before replacing an installed 0.1/0.2 agent with this build. Ordinary matching-build plugin operations remain restart-free.

### Transport

- Install the agent on first use and route subsequent operations through an authenticated IPv4 loopback socket. Remove request and forget agent loads and the per-request system-property reply map.
- Avoid the recurring native JPLIS allocations and JDK dynamic-agent warning spam caused by repeated `loadAgent` calls. Initial installation still has the JVM's normal allocation and warning behavior.
- Use bounded binary UTF-8 frames, a random 256-bit capability obtained through private Attach agent properties, kept out of ordinary system properties/JMX Runtime, fixed admission limits, and absolute upload/connection deadlines. Reject unauthenticated, malformed, oversized, and mismatched-build requests before dispatch.
- Keep long/Unicode operation arguments outside the Attach command. Check the fixed initial bootstrap argument and staged agent path against the portable Attach length limit.
- Define bundled agent classes at installation, so commands and later plugin operations continue after the staged agent file is removed on Linux.

### Staging and classloader diagnostics

- Remember the original CLI path of a staged plugin. Implicit reload rereads and validates that original file and stages its current contents; an inaccessible origin fails before unloading.
- Delete rejected candidates and successfully closed plugin stages. Preserve copies for active or incompletely cleaned loaders, report pending deletion, and bound stage tracking.
- Stop inferring leaks or refusing reload from natural old-generation/major-cycle counts. Explicit audit probes remain separate from normal operations; the retirement capacity guard still runs before mutation.
- Add actual-CLI native-memory stress, authentication/framing/deadline, warning-count, ZGC, staging/origin, deleted-agent, and Java 21 long-Unicode-path regressions. Expand root/private-tmp/PID/mount tests to update origin contents and verify directory cleanup.

The local channel requires a shared network namespace/loopback interface. It uses capability authentication on both platforms, not Linux peer-credential checks. Its trust and cleanup boundaries are documented in README.md.

The additional Windows/JDK 21 CP1252 CI case exposed a launcher limitation: Cyrillic path arguments become question marks before Main. Local Windows Cyrillic-code-page and Linux path tests pass. Use an ASCII JAR path on affected Windows systems. Test logging now uses UTF-8. Full CI is not claimed green for this release.

## 0.2.0-rc.1 - December 3, 2026

This release addresses the independent review of 0.1.0-rc.1. It changes the resident-agent protocol and timeout semantics. Restart a proxy before upgrading an already installed agent; replacing the CLI file cannot replace loaded classes in that JVM.

### Runtime and transport

- Replace temporary request/response files with nonce-keyed requests and replies over the Attach API and target JVM system properties.
- Stage agent/plugin code through the target Linux filesystem view with target UID/GID ownership. Add cross-user, private `/tmp`, and PID/mount-namespace regressions.
- Preserve the real `libraries:` loader in Waterfall's four-argument plugin-classloader constructor.
- Make `--timeout` one total mutation deadline, including synchronous callbacks and all completion waits. Disable lifecycle callbacks during cancelled rollback.
- Remove the permanent global timeout flag. Block the affected plugin; keep snapshot diagnostics available during a busy mutation. Other mutations remain serialized until an executing worker returns.
- Count retained loaders as suspicious only after an observed old-generation collection. Check bounded retirement-history capacity before any unload.
- Separate owned threads from foreign TCCL retainers. Restore identifiable foreign executor context loaders, and report unknown retainers without waiting for their threads to terminate.
- Run lifecycle work on a non-daemon worker with the proxy core TCCL. Replace repeated global stack snapshots with bounded thread-group enumeration.
- Validate new JARs in the CLI before attachment; read only bounded descriptors in the proxy, and retain a target-side hash check against file changes.
- Validate arguments and normalize PIDs before connecting. Return valid JSON for argument errors.
- Accept single-quoted Velocity bind strings. Preserve original failures when rollback fails. Restrict diagnostic-cache cleanup to the mutation-lock owner.
- Check the source/build identity of both CLI and resident agent, including explicit refusal of a legacy 0.1 agent.

### Build, tests, and documentation

- Compile into fresh output directories and atomically replace the built JAR. Use `javac` adjacent to `PROXYCTL_JAVA` when configured.
- Refuse packaging when the embedded build fingerprint does not match current source/build inputs. Add a POSIX launcher alongside PowerShell.
- Add Java/Python unit tests, thirteen targeted review regressions, and Linux UID/namespace tests. Make fixture compilation independent of a prior proxy boot.
- Run full integration suites on Windows and Linux with JDK 25 in CI, in addition to build/unit jobs on JDK 21 and 25.
- Clarify that ThreadLocal handling detects retention and can refuse unload; it does not automatically clear arbitrary thread-local state.
- Attribute the observed BungeeCord shutdown logging error to the independently reproduced JDK 25 StreamHandler/LogDispatcher close-versus-publish race. No JDK or proxy logging patch is applied.

## 0.1.0-rc.1

Initial external CLI/agent implementation and staging validation. Superseded by 0.2.0-rc.1 because of the transport, Waterfall libraries, timeout, classloader, and build issues described above.
