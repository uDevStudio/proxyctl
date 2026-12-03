package dev.proxyctl;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;

final class BungeeRuntime extends RuntimeAdapter {
    BungeeRuntime(Object server, Operation operation) throws Exception {
        super(server, operation);
        Reflect.field(manager.getClass(), "plugins");
        Reflect.field(manager.getClass(), "listenersByPlugin");
        Reflect.field(manager.getClass(), "commandsByPlugin");
        Reflect.field(manager.getClass(), "commandMap");
        Reflect.field(type("net.md_5.bungee.api.plugin.Plugin"), "service");
        Reflect.field(Reflect.call(server, "getScheduler").getClass(), "tasksByPlugin");
        Reflect.field(type("net.md_5.bungee.api.plugin.PluginClassloader"), "allLoaders");
    }
    boolean velocity() { return false; }
    Object description(Object p) throws Exception { return Reflect.call(p, "getDescription"); }
    String id(Object d) throws Exception { return Reflect.call(d, "getName").toString(); }
    Object instance(Object p) { return p; }
    Path source(Object p) throws Exception { return ((File) Reflect.call(p, "getFile")).toPath().toAbsolutePath().normalize(); }
    Set<String> dependencies(Object d, boolean optional) throws Exception { return new HashSet<>((Collection<String>) Reflect.call(d, optional ? "getSoftDepends" : "getDepends")); }
    Object candidate(Path jar) throws Exception {
        try (JarFile file = new JarFile(jar.toFile())) {
            JarEntry entry = file.getJarEntry("bungee.yml");
            if (entry == null) entry = file.getJarEntry("plugin.yml");
            if (entry == null || entry.getSize() > 1048576) throw new IllegalArgumentException("Invalid Bungee descriptor");
            String text;
            try (InputStream in = file.getInputStream(entry)) { text = new String(in.readNBytes(1048577), StandardCharsets.UTF_8); }
            if (text.length() > 1048576) throw new IllegalArgumentException("Descriptor too large");
            Object d = Reflect.call(Reflect.get(manager, "yaml"), "loadAs", text, type("net.md_5.bungee.api.plugin.PluginDescription"));
            Reflect.call(d, "setFile", jar.toFile());
            if (Reflect.call(d, "getName") == null || Reflect.call(d, "getMain") == null) throw new IllegalArgumentException("Incomplete plugin descriptor");
            return d;
        }
    }
    Object load(Path jar) throws Exception {
        Object d = candidate(jar);
        Object library = Reflect.optional(manager, "libraryLoader");
        ClassLoader libraryClassloader = library == null ? null : (ClassLoader) Reflect.call(library, "createLoader", d);
        Class<?> loaderType = type("net.md_5.bungee.api.plugin.PluginClassloader");
        ClassLoader loader;
        try {
            try { loader = (ClassLoader) Reflect.create(loaderType, server, d, jar.toFile(), core, libraryClassloader); }
            catch (NoSuchMethodException e) { loader = (ClassLoader) Reflect.create(loaderType, server, d, jar.toFile(), libraryClassloader); }
        } catch (Throwable failure) {
            if (libraryClassloader instanceof Closeable c) try { c.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            StagedArtifacts.closed(jar);
            throw Reflect.failure(failure);
        }
        Object p = null;
        try {
            ClassLoader pluginLoader = loader;
            p = pluginCall(() -> Reflect.create(pluginLoader.loadClass(Reflect.call(d, "getMain").toString())));
            Reflect.map(manager, "plugins").put(id(d), p);
            Object graph = Reflect.optional(manager, "dependencyGraph");
            if (graph != null) {
                Reflect.call(graph, "addNode", id(d));
                Set<String> deps = dependencies(d, false); deps.addAll(dependencies(d, true));
                for (String dep : deps) if (Reflect.call(manager, "getPlugin", dep) != null) Reflect.call(graph, "putEdge", id(d), dep);
            }
            Object loaded = p;
            pluginCall(() -> Reflect.call(loaded, "onLoad"));
            pluginCall(() -> Reflect.call(loaded, "onEnable"));
            return p;
        } catch (Throwable failure) {
            if (p != null) {
                try { cleanup(p, !operation.expired()); Agent.retire(id(d), loader); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            } else {
                Object partiallyConstructed = Reflect.optional(loader, "plugin");
                if (partiallyConstructed != null) {
                    try { cleanup(partiallyConstructed, !operation.expired()); Agent.retire(id(d), loader); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
                } else {
                    try {
                        closeLoader(loader, "allLoaders"); Agent.retire(id(d), loader);
                        if (libraryClassloader instanceof Closeable c) c.close();
                        StagedArtifacts.closed(jar);
                    } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
                }
            }
            throw Reflect.failure(failure);
        }
    }
    List<String> commands(Object p) throws Exception {
        return locked(manager, "commandsLock", () -> {
            Collection<?> owned = (Collection<?>) Reflect.call(Reflect.get(manager, "commandsByPlugin"), "get", p);
            List<String> result = new ArrayList<>();
            for (var entry : Reflect.map(manager, "commandMap").entrySet()) if (owned.contains(entry.getValue())) result.add(entry.getKey().toString());
            return result;
        });
    }
    int listeners(Object p) throws Exception { return ((Collection<?>) Reflect.call(Reflect.get(manager, "listenersByPlugin"), "get", p)).size(); }
    int tasks(Object p) throws Exception { return ((Collection<?>) Reflect.call(Reflect.get(Reflect.call(server, "getScheduler"), "tasksByPlugin"), "get", p)).size(); }
    void cleanup(Object p, boolean lifecycle) throws Exception {
        ClassLoader loader = p.getClass().getClassLoader();
        List<Exception> failures = new ArrayList<>();
        if (lifecycle) step(failures, () -> pluginCall(() -> Reflect.call(p, "onDisable")));
        step(failures, () -> Reflect.call(manager, "unregisterListeners", p));
        step(failures, () -> Reflect.call(manager, "unregisterCommands", p));
        step(failures, () -> Reflect.call(Reflect.call(server, "getScheduler"), "cancel", p));
        step(failures, () -> { stopExecutor(p, "service"); return null; });
        step(failures, () -> { stopDedicatedExecutors(loader); return null; });
        step(failures, () -> { resetForeignContextLoaders(loader); return null; });
        step(failures, () -> { checkThreads(loader); return null; });
        step(failures, () -> { checkThreadLocals(loader); return null; });
        if (!failures.isEmpty()) {
            Exception failure = new IllegalStateException("Bungee cleanup incomplete; plugin retained and blocked until restart");
            failures.forEach(failure::addSuppressed); throw failure;
        }
        Reflect.map(manager, "plugins").entrySet().removeIf(e -> e.getValue() == p);
        Object graph = Reflect.optional(manager, "dependencyGraph");
        if (graph != null) Reflect.call(graph, "removeNode", id(description(p)));
        Object library = Reflect.optional(loader, "libraryLoader");
        closeLoader(loader, "allLoaders");
        if (library instanceof Closeable c) c.close();
        StagedArtifacts.closed(source(p));
        report.append("Removed commands/listeners/tasks, terminated plugin executor, closed JAR/classloader\n");
    }
    private void step(List<Exception> failures, java.util.concurrent.Callable<?> body) {
        try { body.call(); } catch (Throwable t) { failures.add(Reflect.failure(t)); }
    }
}
