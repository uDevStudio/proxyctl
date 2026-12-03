package dev.proxyctl;

import java.io.*;
import java.lang.instrument.*;
import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;

public final class Agent {
    private static final ReentrantLock lock = new ReentrantLock();
    private static final Set<String> blocked = new HashSet<>();
    private static final ArrayDeque<Retired> retired = new ArrayDeque<>();
    private static volatile boolean timedOut;
    private record Retired(String id, WeakReference<ClassLoader> loader, long time) { }
    static void retire(String id, ClassLoader loader) {
        retired.removeIf(r -> r.loader.get() == null && retired.size() >= 128);
        if (retired.size() >= 128) throw new IllegalStateException("Retired loader tracking limit exceeded; restart required");
        retired.addLast(new Retired(id, new WeakReference<>(loader), System.currentTimeMillis()));
    }
    public static void capture(Object value) { Discovery.capture(value); }
    public static void agentmain(String argument, Instrumentation instrumentation) {
        Thread worker = new Thread(() -> run(Path.of(argument), instrumentation), "ProxyCtl operation");
        worker.setDaemon(true);
        worker.setContextClassLoader(ClassLoader.getSystemClassLoader());
        worker.start();
    }
    private static void run(Path input, Instrumentation instrumentation) {
        Properties result = new Properties();
        StringBuilder report = new StringBuilder();
        boolean held = false;
        Thread operation = Thread.currentThread();
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(60000);
                timedOut = true;
                operation.interrupt();
                Properties timeout = new Properties();
                timeout.setProperty("status", "ERROR");
                timeout.setProperty("report", "Operation exceeded 60 seconds. A plugin callback may still be running. Further mutations are blocked; restart the proxy. No unsafe thread termination was attempted.");
                Path temporary = input.resolveSibling("timeout.tmp");
                try (OutputStream out = Files.newOutputStream(temporary, StandardOpenOption.CREATE_NEW)) { timeout.store(out, null); }
                Files.move(temporary, input.resolveSibling("response.properties"), StandardCopyOption.ATOMIC_MOVE);
            } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            catch (Exception failure) { System.err.println("ProxyCtl watchdog response error: " + failure); }
        }, "ProxyCtl deadline");
        watchdog.setDaemon(true);
        try {
            Properties request = new Properties();
            try (InputStream in = Files.newInputStream(input)) { request.load(in); }
            if (!request.getProperty("pid").equals(Long.toString(ProcessHandle.current().pid()))) throw new IllegalStateException("PID mismatch");
            if (Long.parseLong(request.getProperty("deadline")) < System.currentTimeMillis()) throw new IllegalStateException("Expired request");
            held = lock.tryLock();
            if (!held) throw new IllegalStateException("Another operation is running. Do not retry until it finishes.");
            watchdog.start();
            instrumentation.redefineModule(Object.class.getModule(), Set.of(), Map.of(), Map.of("java.lang", Set.of(Agent.class.getModule()), "java.util.concurrent", Set.of(Agent.class.getModule())), Set.of(), Map.of());
            int timeout = Integer.parseInt(request.getProperty("timeout", "10"));
            if (timeout < 1 || timeout > 30) throw new IllegalArgumentException("Timeout must be 1..30 seconds");
            String op = request.getProperty("op");
            if (!Set.of("list", "inspect", "load", "unload", "reload", "audit").contains(op)) throw new IllegalArgumentException("Unknown operation: " + op);
            Object server = Discovery.find(instrumentation, request);
            RuntimeAdapter runtime = server.getClass().getName().startsWith("com.velocitypowered.") ? new VelocityRuntime(server, report, timeout) : new BungeeRuntime(server, report, timeout);
            report.append("Proxy: ").append(Reflect.call(server, "getVersion")).append(" JVM: ").append(System.getProperty("java.version")).append('\n');
            if (op.equals("list")) {
                for (Object p : runtime.plugins()) runtime.describe(p);
            } else if (op.equals("inspect")) {
                Object p = runtime.find(request.getProperty("target")); runtime.describe(p);
                Path source = runtime.source(p);
                if (source != null) report.append("SHA-256: ").append(RuntimeAdapter.sha(source)).append('\n');
                report.append("Owned threads: ").append(runtime.ownedThreads(runtime.instance(p).getClass().getClassLoader())).append('\n');
            } else if (op.equals("audit")) {
                if (Boolean.parseBoolean(request.getProperty("gc", "false"))) {
                    System.gc(); Thread.sleep(250); System.gc(); Thread.sleep(250);
                }
                int alive = 0;
                for (Retired r : retired) {
                    boolean retained = r.loader.get() != null;
                    report.append(r.id).append(" loader=").append(retained ? "RETAINED" : "COLLECTED").append(" ageMs=").append(System.currentTimeMillis() - r.time).append('\n');
                    if (retained) alive++;
                    if (retained && Boolean.parseBoolean(request.getProperty("gc", "false"))) blocked.add(r.id.toLowerCase(Locale.ROOT));
                }
                report.append("Retired classloaders retained: ").append(alive).append('/').append(retired.size()).append(" blocked=").append(blocked).append('\n');
                report.append("Loaded classes: ").append(ManagementFactory.getClassLoadingMXBean().getLoadedClassCount()).append(" unloaded total: ").append(ManagementFactory.getClassLoadingMXBean().getUnloadedClassCount()).append('\n');
                report.append("Heap used bytes: ").append(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()).append(" live threads: ").append(ManagementFactory.getThreadMXBean().getThreadCount()).append('\n');
                for (var pool : ManagementFactory.getMemoryPoolMXBeans()) if (pool.getName().contains("Metaspace") || pool.getName().contains("CodeHeap")) report.append(pool.getName()).append(" used bytes: ").append(pool.getUsage().getUsed()).append('\n');
                for (var pool : ManagementFactory.getPlatformMXBeans(java.lang.management.BufferPoolMXBean.class)) report.append("Buffer ").append(pool.getName()).append(" bytes: ").append(pool.getMemoryUsed()).append('\n');
                if (Boolean.parseBoolean(request.getProperty("gc", "false")) && alive > 0) throw new IllegalStateException("Classloader collection not confirmed; inspect heap roots before further reloads");
            } else {
                int players = ((Number) Reflect.call(server, runtime.velocity() ? "getPlayerCount" : "getOnlineCount")).intValue();
                mutate(runtime, request, report, players);
            }
            result.setProperty("status", "OK");
        } catch (Throwable failure) {
            result.setProperty("status", "ERROR");
            StringWriter error = new StringWriter(); failure.printStackTrace(new PrintWriter(error));
            report.append("ERROR: ").append(error);
            clearDiagnosticCaches(instrumentation);
        } finally {
            watchdog.interrupt();
            if (held) lock.unlock();
            result.setProperty("report", report.toString());
            try {
                Path temporary = input.resolveSibling("response.tmp");
                try (OutputStream out = Files.newOutputStream(temporary, StandardOpenOption.CREATE_NEW)) { result.store(out, null); }
                Files.move(temporary, input.resolveSibling("response.properties"), StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable failure) { System.err.println("ProxyCtl response error: " + failure); }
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
                    for (Retired r : retired) if (r.loader.get() == c.getClassLoader()) { Reflect.call(cache, "invalidate", key); break; }
                }
                Reflect.call(cache, "cleanUp");
            }
        } catch (Exception failure) { System.err.println("ProxyCtl diagnostic cache cleanup failed: " + failure); }
    }
    private static void mutate(RuntimeAdapter runtime, Properties request, StringBuilder report, int players) throws Exception {
        if (timedOut) throw new IllegalStateException("REFUSED a previous operation timed out; restart required");
        if (blocked.size() >= 128) throw new IllegalStateException("REFUSED blocked-plugin tracking limit reached; restart required");
        String op = request.getProperty("op");
        if (players > 0 && !Boolean.parseBoolean(request.getProperty("online", "false"))) throw new IllegalStateException("REFUSED " + players + " connected players; --online is required after qualification on your staging copy");
        String target = request.getProperty("target");
        if (target == null) throw new IllegalArgumentException("Target is required");
        Object plugin = op.equals("load") ? null : runtime.find(target);
        Path jar = op.equals("load") ? Path.of(target).toRealPath() : runtime.source(plugin);
        Path replacement = request.containsKey("replacement") ? Path.of(request.getProperty("replacement")).toRealPath() : jar;
        String id = plugin == null ? runtime.id(runtime.candidate(jar)) : runtime.id(runtime.description(plugin));
        if (id.length() > 128 || id.isBlank() || id.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Invalid plugin ID");
        String key = id.toLowerCase(Locale.ROOT);
        if (blocked.contains(key)) throw new IllegalStateException("REFUSED plugin is blocked after an incomplete operation; restart required: " + id);
        int pending = 0;
        for (Retired r : retired) if (r.id.equalsIgnoreCase(id) && r.loader.get() != null) pending++;
        if (pending >= 3) throw new IllegalStateException("REFUSED three previous classloaders remain; run audit --gc in staging and investigate heap roots");
        if (plugin != null) runtime.checkUnload(plugin);
        String expectedSha = null;
        if (!op.equals("unload")) {
            RuntimeAdapter.validateJar(replacement);
            Object desc = runtime.candidate(replacement);
            if (!runtime.id(desc).equalsIgnoreCase(id)) throw new IllegalArgumentException("Replacement plugin ID differs");
            runtime.checkLoad(desc, plugin == null ? null : id);
            expectedSha = RuntimeAdapter.sha(replacement);
            report.append("Candidate SHA-256: ").append(expectedSha).append('\n');
        }
        if (plugin != null) {
            report.append("Before unload: "); runtime.describe(plugin);
            ClassLoader loader = runtime.instance(plugin).getClass().getClassLoader();
            try { runtime.cleanup(plugin, true); }
            catch (Throwable failure) { blocked.add(key); throw Reflect.failure(failure); }
            retire(id, loader);
            plugin = null;
            loader = null;
            report.append("UNLOADED ").append(id).append("; classloader collection pending (audit)\n");
            if (timedOut) { blocked.add(key); throw new IllegalStateException("Cleanup returned after deadline; further mutations blocked until restart"); }
        }
        if (!op.equals("unload")) {
            if (timedOut || Thread.currentThread().isInterrupted()) throw new IllegalStateException("Operation interrupted before load; restart required");
            if (!RuntimeAdapter.sha(replacement).equals(expectedSha)) { blocked.add(key); throw new IllegalStateException("JAR changed during operation; reload aborted"); }
            Object loaded;
            try {
                loaded = runtime.load(replacement);
            } catch (Throwable failure) {
                blocked.add(key);
                throw new IllegalStateException("Load failed; cleanup attempted, automatic rollback not claimed; plugin blocked until restart", failure);
            }
            report.append("LOADED "); runtime.describe(loaded);
        }
    }
}
