package dev.proxyctl;

import java.io.*;
import java.lang.instrument.*;
import java.lang.management.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;

public final class Agent {
    public static final String BUILD_ID = Wire.BUILD;
    private static final ReentrantLock mutation = new ReentrantLock();
    private static final Set<String> blocked = ConcurrentHashMap.newKeySet();
    private static final RetirementHistory retired = new RetirementHistory(128);
    private static volatile Operation active;
    private static volatile View latest;
    private record PluginView(String id, String source, String origin, String generation, String report) { }
    private record View(String version, long captured, List<PluginView> plugins) { }
    public static void capture(Object value) { Discovery.capture(value); }
    static void retire(String id, ClassLoader loader) { retired.add(id, loader); }
    static Properties execute(Properties request, Instrumentation instrumentation) {
        try {
            String op = request.getProperty("op", "");
            if (Set.of("list", "inspect", "resolve", "audit").contains(op)) return diagnostic(request, instrumentation);
            if (!Set.of("load", "unload", "reload").contains(op)) throw new IllegalArgumentException("Unknown operation: " + op);
            int seconds = Integer.parseInt(request.getProperty("timeout", "60"));
            if (seconds < 1 || seconds > 600) throw new IllegalArgumentException("--timeout must be 1..600 seconds");
            Operation operation = new Operation(seconds);
            FutureTask<Properties> task = new FutureTask<>(() -> runMutation(request, instrumentation, operation));
            Thread worker = new Thread(task, "ProxyCtl lifecycle");
            worker.setDaemon(false); worker.setContextClassLoader(ClassLoader.getSystemClassLoader()); operation.worker = worker; worker.start();
            try { return task.get(operation.remaining(), TimeUnit.NANOSECONDS); }
            catch (TimeoutException failure) {
                operation.cancelled = true;
                if (operation.pluginId != null) blocked.add(operation.pluginId.toLowerCase(Locale.ROOT));
                worker.interrupt();
                return Wire.response("ERROR", "Operation deadline exceeded after " + seconds + " seconds. A callback may still be running; affected plugin=" + operation.pluginId + ". Diagnostics remain available. No lifecycle callback will be retried after cancellation; other plugins are not permanently blocked.");
            }
        } catch (Throwable failure) { return Wire.response("ERROR", failure.toString()); }
    }
    private static RuntimeAdapter runtime(Object server, Operation operation) throws Exception {
        return server.getClass().getName().startsWith("com.velocitypowered.") ? new VelocityRuntime(server, operation) : new BungeeRuntime(server, operation);
    }
    private static void openModules(Instrumentation instrumentation) {
        instrumentation.redefineModule(Object.class.getModule(), Set.of(), Map.of(), Map.of("java.lang", Set.of(Agent.class.getModule()), "java.util.concurrent", Set.of(Agent.class.getModule())), Set.of(), Map.of());
    }
    private static View snapshot(RuntimeAdapter runtime) throws Exception {
        List<PluginView> plugins = new ArrayList<>();
        for (Object plugin : runtime.plugins()) {
            int start = runtime.report.length();
            runtime.describe(plugin);
            String description = runtime.report.substring(start); runtime.report.setLength(start);
            Path source = runtime.source(plugin);
            Object main = runtime.instance(plugin);
            String generation = main == null ? "none" : Integer.toHexString(System.identityHashCode(main.getClass().getClassLoader()));
            if (main != null && main.getClass().getClassLoader() != runtime.core) description += "  ownedThreads=" + runtime.ownedThreads(main.getClass().getClassLoader()) + '\n';
            String origin = source == null ? null : StagedArtifacts.origin(source);
            if (origin != null) description += "  origin=" + origin + '\n';
            plugins.add(new PluginView(runtime.id(runtime.description(plugin)), source == null ? null : source.toString(), origin, generation, description));
        }
        return new View(Reflect.call(runtime.server, "getVersion").toString(), System.currentTimeMillis(), List.copyOf(plugins));
    }
    private static Properties runMutation(Properties request, Instrumentation instrumentation, Operation operation) {
        boolean held = false;
        RuntimeAdapter runtime = null;
        Path staged = null;
        try {
            if (request.containsKey("staged")) {
                StagedArtifacts.register(request);
                staged = Path.of(request.getProperty("staged"));
            }
            held = mutation.tryLock();
            if (!held) throw new IllegalStateException("Another mutation is running; list, inspect and audit remain available");
            active = operation;
            openModules(instrumentation);
            Object server = Discovery.find(instrumentation, request);
            Thread.currentThread().setContextClassLoader(server.getClass().getClassLoader());
            runtime = runtime(server, operation);
            latest = snapshot(runtime);
            operation.report.append("Proxy: ").append(latest.version).append(" JVM: ").append(System.getProperty("java.version")).append('\n');
            mutate(runtime, request, operation);
            operation.check();
            return Wire.response("OK", operation.report.toString());
        } catch (Throwable failure) {
            if (operation.cancelled && operation.pluginId != null) blocked.add(operation.pluginId.toLowerCase(Locale.ROOT));
            StringWriter error = new StringWriter(); failure.printStackTrace(new PrintWriter(error)); operation.report.append("ERROR: ").append(error);
            if (held) clearDiagnosticCaches(instrumentation);
            return Wire.response("ERROR", operation.report.toString());
        } finally {
            if (staged != null) StagedArtifacts.discard(staged);
            if (held) {
                if (runtime != null) try { latest = snapshot(runtime); } catch (Exception failure) { operation.report.append("Snapshot refresh failed: ").append(failure).append('\n'); }
                active = null; mutation.unlock();
            }
        }
    }
    private static Properties diagnostic(Properties request, Instrumentation instrumentation) throws Exception {
        String op = request.getProperty("op");
        if (op.equals("audit")) return audit(request);
        if (mutation.tryLock()) {
            try {
                openModules(instrumentation);
                Object server = Discovery.find(instrumentation, request);
                latest = snapshot(runtime(server, new Operation(10)));
            } finally { mutation.unlock(); }
        }
        View view = latest;
        Operation running = active;
        String progress = "Snapshot captured=" + (view == null ? "not yet available" : view.captured) + " mutation=" + (running == null ? "idle" : running.pluginId == null ? "preflight" : running.pluginId) + '\n';
        if (view == null) return Wire.response("ERROR", progress + "Retry diagnostics after discovery completes");
        StringBuilder report = new StringBuilder("Proxy: " + view.version + " JVM: " + System.getProperty("java.version") + '\n' + progress);
        Properties result;
        if (op.equals("list")) {
            for (PluginView plugin : view.plugins) report.append(plugin.report).append(blocked.contains(plugin.id.toLowerCase(Locale.ROOT)) ? "  state=BLOCKED\n" : "");
            return Wire.response("OK", report.toString());
        }
        PluginView plugin = view.plugins.stream().filter(p -> p.id.equalsIgnoreCase(request.getProperty("target", ""))).findFirst().orElseThrow(() -> new IllegalArgumentException("Plugin not loaded: " + request.getProperty("target")));
        report.append(plugin.report);
        if (running == null && plugin.source != null) {
            if (Files.isRegularFile(Path.of(plugin.source))) report.append("SHA-256: ").append(JarChecks.sha(Path.of(plugin.source))).append('\n');
            else report.append("Source JAR is missing; supply a replacement or restore its original path\n");
        }
        if (blocked.contains(plugin.id.toLowerCase(Locale.ROOT))) report.append("state=BLOCKED\n");
        result = Wire.response("OK", report.toString());
        if (plugin.source != null) result.setProperty("source", plugin.source);
        if (plugin.origin != null) result.setProperty("origin", plugin.origin);
        result.setProperty("generation", plugin.generation);
        if (op.equals("resolve") && plugin.source == null) return Wire.response("ERROR", "Plugin has no reloadable source JAR");
        return result;
    }
    private static Properties audit(Properties request) throws Exception {
        boolean gc = Boolean.parseBoolean(request.getProperty("gc", "false"));
        long probe = retired.probe();
        Map<String,Long> before = RetirementHistory.oldCollections();
        if (gc) {
            System.gc(); Thread.sleep(250); System.gc(); Thread.sleep(250);
            if (active == null && !RetirementHistory.oldCollections().equals(before)) retired.confirm(probe);
        }
        Map<String,Long> collections = RetirementHistory.oldCollections();
        StringBuilder report = new StringBuilder("Observed old-generation collections: " + collections + '\n');
        List<RetirementHistory.Retired> history = retired.snapshot();
        int retained = 0; int survived = 0;
        for (var entry : history) {
            boolean live = entry.loader().get() != null;
            boolean suspicious = live && entry.confirmed();
            if (live) retained++;
            if (suspicious) survived++;
            report.append(entry.id()).append(" loader=").append(live ? suspicious ? "LIVE_AFTER_REQUESTED_GC" : "UNVERIFIED" : "COLLECTED").append(" ageMs=").append(System.currentTimeMillis() - entry.time()).append('\n');
            if (gc && suspicious && active == null) blocked.add(entry.id().toLowerCase(Locale.ROOT));
        }
        report.append("Retired classloaders retained: ").append(retained).append('/').append(history.size()).append(" survived-requested-GC=").append(survived).append(" blocked=").append(blocked).append('\n');
        report.append(StagedArtifacts.report());
        report.append("Mutation: ").append(active == null ? "idle" : "active; collection conclusions are deferred").append('\n');
        report.append("Loaded classes: ").append(ManagementFactory.getClassLoadingMXBean().getLoadedClassCount()).append(" unloaded total: ").append(ManagementFactory.getClassLoadingMXBean().getUnloadedClassCount()).append('\n');
        report.append("Heap used bytes: ").append(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()).append(" live threads: ").append(ManagementFactory.getThreadMXBean().getThreadCount()).append('\n');
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) if (pool.getName().contains("Metaspace") || pool.getName().contains("CodeHeap")) report.append(pool.getName()).append(" used bytes: ").append(pool.getUsage().getUsed()).append('\n');
        for (var pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) report.append("Buffer ").append(pool.getName()).append(" bytes: ").append(pool.getMemoryUsed()).append('\n');
        return Wire.response(gc && survived > 0 && active == null ? "ERROR" : "OK", report.toString());
    }
    private static void mutate(RuntimeAdapter runtime, Properties request, Operation operation) throws Exception {
        operation.check();
        String op = request.getProperty("op");
        if (blocked.size() >= 128) throw new IllegalStateException("REFUSED blocked-plugin tracking limit reached");
        int players = ((Number) Reflect.call(runtime.server, runtime.velocity() ? "getPlayerCount" : "getOnlineCount")).intValue();
        if (players > 0 && !Boolean.parseBoolean(request.getProperty("online", "false"))) throw new IllegalStateException("REFUSED " + players + " connected players; --online is required after staging qualification");
        retired.requireCapacity(op.equals("reload") ? 2 : 1);
        String target = request.getProperty("target");
        if (target == null) throw new IllegalArgumentException("Target is required");
        Object plugin = op.equals("load") ? null : runtime.find(target);
        if (plugin != null && request.containsKey("generation") && !request.getProperty("generation").equals(Integer.toHexString(System.identityHashCode(runtime.instance(plugin).getClass().getClassLoader())))) throw new IllegalStateException("Plugin changed during CLI preflight; retry the operation");
        Path replacement = op.equals("unload") ? null : Path.of(op.equals("load") ? target : request.getProperty("replacement"));
        Object candidate = null;
        String expected = request.getProperty("validated-sha256", "");
        if (replacement != null) {
            if (!expected.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Missing CLI validation fingerprint");
            if (Files.size(replacement) > JarChecks.MAX_JAR || !JarChecks.sha(replacement).equals(expected)) throw new IllegalStateException("JAR changed after CLI validation");
            candidate = runtime.candidate(replacement);
        }
        String id = plugin == null ? runtime.id(candidate) : runtime.id(runtime.description(plugin));
        operation.pluginId = id;
        if (id.length() > 128 || id.isBlank() || id.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Invalid plugin ID");
        String key = id.toLowerCase(Locale.ROOT);
        if (blocked.contains(key)) throw new IllegalStateException("REFUSED plugin is blocked after an incomplete operation; restart required: " + id);
        if (plugin != null) runtime.checkUnload(plugin);
        if (candidate != null) {
            if (!runtime.id(candidate).equalsIgnoreCase(id)) throw new IllegalArgumentException("Replacement plugin ID differs");
            runtime.checkLoad(candidate, plugin == null ? null : id);
            operation.report.append("Candidate SHA-256: ").append(expected).append('\n');
        }
        operation.check();
        if (plugin != null) {
            operation.report.append("Before unload: "); runtime.describe(plugin);
            ClassLoader loader = runtime.instance(plugin).getClass().getClassLoader();
            try { runtime.cleanup(plugin, true); }
            catch (Throwable failure) { blocked.add(key); throw Reflect.failure(failure); }
            retire(id, loader);
            plugin = null; loader = null;
            operation.report.append("UNLOADED ").append(id).append("; classloader collection pending (audit)\n");
        }
        operation.check();
        if (replacement != null) {
            if (!JarChecks.sha(replacement).equals(expected)) { blocked.add(key); throw new IllegalStateException("JAR changed during operation"); }
            try {
                StagedArtifacts.using(replacement);
                Object loaded = runtime.load(replacement);
                operation.check(); operation.report.append("LOADED "); runtime.describe(loaded);
            } catch (Throwable failure) { blocked.add(key); throw new IllegalStateException("Load failed; available cleanup attempted; affected plugin blocked until restart", failure); }
        }
    }
    private static void clearDiagnosticCaches(Instrumentation instrumentation) {
        try {
            for (Class<?> type : instrumentation.getAllLoadedClasses()) {
                if (!type.getName().equals("com.google.inject.internal.util.StackTraceElements")) continue;
                Object cache = Reflect.get(type, "lineNumbersCache");
                Map<?,?> entries = (Map<?,?>) Reflect.call(cache, "asMap");
                for (Object key : new ArrayList<>(entries.keySet())) {
                    if (!(key instanceof Class<?> c)) continue;
                    for (var entry : retired.snapshot()) if (entry.loader().get() == c.getClassLoader()) { Reflect.call(cache, "invalidate", key); break; }
                }
                Reflect.call(cache, "cleanUp");
            }
        } catch (Exception failure) { System.err.println("ProxyCtl diagnostic cache cleanup failed: " + failure); }
    }
}
