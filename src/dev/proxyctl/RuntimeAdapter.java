package dev.proxyctl;

import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.Lock;
import java.util.jar.*;

abstract class RuntimeAdapter {
    final Object server;
    final Object manager;
    final ClassLoader core;
    final StringBuilder report;
    final int timeout;
    RuntimeAdapter(Object server, StringBuilder report, int timeout) throws Exception {
        this.server = server;
        this.manager = Reflect.call(server, "getPluginManager");
        this.core = server.getClass().getClassLoader();
        this.report = report;
        this.timeout = timeout;
    }
    Class<?> type(String name) throws Exception { return Class.forName(name, false, core); }
    abstract boolean velocity();
    abstract Object description(Object plugin) throws Exception;
    abstract String id(Object description) throws Exception;
    abstract Object instance(Object plugin) throws Exception;
    abstract Path source(Object plugin) throws Exception;
    abstract Set<String> dependencies(Object description, boolean optional) throws Exception;
    abstract Object candidate(Path jar) throws Exception;
    abstract Object load(Path jar) throws Exception;
    abstract void cleanup(Object plugin, boolean lifecycle) throws Exception;
    abstract List<String> commands(Object plugin) throws Exception;
    abstract int listeners(Object plugin) throws Exception;
    abstract int tasks(Object plugin) throws Exception;
    Collection<?> plugins() throws Exception { return new ArrayList<>((Collection<?>) Reflect.call(manager, "getPlugins")); }
    Object find(String requested) throws Exception {
        for (Object p : plugins()) if (id(description(p)).equalsIgnoreCase(requested)) return p;
        throw new IllegalArgumentException("Plugin not loaded: " + requested);
    }
    Set<String> claims(Object desc) throws Exception {
        Set<String> ids = new HashSet<>(); ids.add(id(desc).toLowerCase(Locale.ROOT));
        Object provided = Reflect.optional(desc, "providedIds");
        if (provided instanceof Collection<?> c) for (Object v : c) ids.add(v.toString().toLowerCase(Locale.ROOT));
        return ids;
    }
    void protectedPlugin(Object desc) throws Exception {
        for (String name : claims(desc)) {
            if (Set.of("velocity", "bungeecord", "waterfall", "nullcordx", "luckperms", "viaversion", "viabackwards", "viarewind", "floodgate", "geyser", "geyser-velocity", "geyser-bungee", "packetevents", "limboapi", "protocolize").contains(name) || name.startsWith("cmd_") || name.startsWith("reconnect_")) {
                throw new IllegalStateException("REFUSED protected protocol/auth/core plugin: " + name + "; use a proxy restart");
            }
        }
    }
    void checkLoad(Object desc, String replacing) throws Exception {
        protectedPlugin(desc);
        Set<String> claimed = claims(desc);
        Set<String> available = new HashSet<>();
        for (Object p : plugins()) {
            Object d = description(p);
            if (replacing != null && id(d).equalsIgnoreCase(replacing)) continue;
            for (String name : claims(d)) {
                if (claimed.contains(name)) throw new IllegalStateException("REFUSED duplicate plugin ID: " + name);
                available.add(name);
            }
        }
        for (String dependency : dependencies(desc, false)) if (!available.contains(dependency.toLowerCase(Locale.ROOT))) throw new IllegalStateException("REFUSED missing dependency: " + dependency);
    }
    void checkUnload(Object plugin) throws Exception {
        Object desc = description(plugin); protectedPlugin(desc);
        Set<String> names = claims(desc);
        for (Object other : plugins()) {
            if (other == plugin) continue;
            Set<String> deps = dependencies(description(other), false);
            deps.addAll(dependencies(description(other), true));
            for (String dep : deps) if (names.contains(dep.toLowerCase(Locale.ROOT))) throw new IllegalStateException("REFUSED dependent plugin: " + id(description(other)) + " -> " + dep + " (including optional dependency)");
        }
        Object main = instance(plugin);
        if (main == null || !(main.getClass().getClassLoader() instanceof java.net.URLClassLoader)) throw new IllegalStateException("REFUSED unsupported plugin classloader");
    }
    void describe(Object p) throws Exception {
        Object d = description(p);
        report.append(id(d)).append(" source=").append(source(p));
        Object main = instance(p);
        report.append(" loader=").append(main == null ? "none" : Integer.toHexString(System.identityHashCode(main.getClass().getClassLoader()))).append('\n');
        if (main != null) report.append("  commands=").append(commands(p)).append(" listeners=").append(listeners(p)).append(" tasks=").append(tasks(p)).append('\n');
    }
    void stopExecutor(Object owner, String name) throws Exception {
        Object value = Reflect.optional(owner, name);
        if (value instanceof ExecutorService service) {
            service.shutdown();
            if (!service.awaitTermination(timeout, TimeUnit.SECONDS)) throw new IllegalStateException("Executor did not terminate; classloader retained, restart required");
        }
    }
    void closeLoader(ClassLoader loader, String registry) throws Exception {
        Object all = Reflect.get(loader.getClass(), registry);
        if (!(all instanceof Set<?> set) || !set.contains(loader)) throw new IllegalStateException("Classloader registry mismatch");
        set.remove(loader);
        ((Closeable) loader).close();
    }
    List<String> ownedThreads(ClassLoader loader) throws Exception {
        List<String> result = new ArrayList<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t == Thread.currentThread() || !t.isAlive()) continue;
            Object task = threadTask(t);
            Object pool = Reflect.optional(task, "this$0");
            boolean poolOwned = pool instanceof ThreadPoolExecutor executor && Reflect.references(executor.getThreadFactory(), loader);
            if (t.getClass().getClassLoader() == loader || t.getContextClassLoader() == loader || Reflect.references(task, loader) || poolOwned) result.add(t.getName() + ":" + t.getState());
        }
        return result;
    }
    private Object threadTask(Thread thread) {
        Object target = Reflect.optional(thread, "target");
        if (target != null) return target;
        Object holder = Reflect.optional(thread, "holder");
        if (holder == null) return null;
        Object task = Reflect.optional(holder, "task");
        return task != null ? task : Reflect.optional(holder, "target");
    }
    void stopDedicatedExecutors(ClassLoader loader) throws Exception {
        Set<ThreadPoolExecutor> pools = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            Object task = threadTask(thread);
            if (task == null) continue;
            Object owner = Reflect.optional(task, "this$0");
            if (owner instanceof ThreadPoolExecutor pool && pool.getThreadFactory().getClass().getClassLoader() == loader) pools.add(pool);
        }
        for (ThreadPoolExecutor pool : pools) {
            if (pool instanceof ScheduledThreadPoolExecutor scheduled) {
                scheduled.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
                scheduled.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
            }
            pool.shutdown();
        }
        for (ThreadPoolExecutor pool : pools) if (!pool.awaitTermination(timeout, TimeUnit.SECONDS)) throw new IllegalStateException("Dedicated plugin executor failed to terminate");
        if (!pools.isEmpty()) report.append("Terminated ").append(pools.size()).append(" dedicated executor(s) whose ThreadFactory belongs to the plugin\n");
    }
    void checkThreadLocals(ClassLoader loader) throws Exception {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread == Thread.currentThread()) continue;
            for (String name : List.of("threadLocals", "inheritableThreadLocals")) {
                Object locals = Reflect.optional(thread, name);
                if (locals == null) continue;
                Object[] table = (Object[]) Reflect.get(locals, "table");
                for (Object entry : table) {
                    if (entry == null) continue;
                    Object value = Reflect.get(entry, "value");
                    if (Reflect.references(value, loader) || Reflect.references(((java.lang.ref.Reference<?>) entry).get(), loader)) throw new IllegalStateException("ThreadLocal retains plugin on thread " + thread.getName() + "; restart required");
                }
            }
        }
    }
    void checkThreads(ClassLoader loader) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
        List<String> threads;
        do {
            threads = ownedThreads(loader);
            if (threads.isEmpty()) return;
            Thread.sleep(25);
        } while (System.nanoTime() < end);
        throw new IllegalStateException("Plugin-owned live threads remain: " + threads + "; classloader retained, restart required");
    }
    static String sha(Path jar) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(jar)) { byte[] buffer = new byte[65536]; int n; while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n); }
        return HexFormat.of().formatHex(digest.digest());
    }
    static void validateJar(Path jar) throws Exception {
        if (!Files.isRegularFile(jar) || Files.size(jar) > 256L * 1024 * 1024) throw new IllegalArgumentException("Invalid or oversized plugin JAR");
        try (JarFile file = new JarFile(jar.toFile(), true)) {
            boolean metadata = file.getJarEntry("velocity-plugin.json") != null || file.getJarEntry("bungee.yml") != null || file.getJarEntry("plugin.yml") != null;
            if (!metadata) throw new IllegalArgumentException("No proxy plugin descriptor in JAR");
            byte[] buffer = new byte[65536]; long total = 0;
            Enumeration<JarEntry> entries = file.entries();
            while (entries.hasMoreElements()) {
                JarEntry e = entries.nextElement();
                if (e.isDirectory()) continue;
                try (InputStream in = file.getInputStream(e)) {
                    int n; while ((n = in.read(buffer)) != -1) { total += n; if (total > 512L * 1024 * 1024) throw new IOException("Expanded JAR exceeds limit"); }
                }
            }
        }
    }
    static <T> T locked(Object owner, String name, Callable<T> body) throws Exception {
        Object value = Reflect.optional(owner, name);
        Lock lock = value instanceof java.util.concurrent.locks.ReadWriteLock r ? r.writeLock() : value instanceof Lock l ? l : null;
        if (lock != null) lock.lock();
        try { return body.call(); } finally { if (lock != null) lock.unlock(); }
    }
}
