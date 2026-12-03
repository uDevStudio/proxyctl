package dev.proxyctl;

import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

final class VelocityRuntime extends RuntimeAdapter {
    VelocityRuntime(Object server, StringBuilder report, int timeout) throws Exception {
        super(server, report, timeout);
        Reflect.field(manager.getClass(), "pluginsById");
        Reflect.field(manager.getClass(), "pluginInstances");
        Reflect.field(type("com.velocitypowered.proxy.plugin.PluginClassLoader"), "loaders");
        Reflect.field(Reflect.call(server, "getEventManager").getClass(), "handlersByType");
        Reflect.field(Reflect.call(server, "getEventManager").getClass(), "handlerComparator");
        Reflect.field(Reflect.call(server, "getCommandManager").getClass(), "dispatcher");
        Reflect.field(type("com.velocitypowered.proxy.plugin.loader.VelocityPluginContainer"), "service");
        Reflect.field(type("com.velocitypowered.proxy.event.VelocityEventManager$HandlerRegistration"), "handler");
    }
    boolean velocity() { return true; }
    Object description(Object p) throws Exception { return Reflect.call(p, "getDescription"); }
    String id(Object d) throws Exception { return Reflect.call(d, "getId").toString(); }
    Object instance(Object p) throws Exception { return Reflect.unwrap(Reflect.call(p, "getInstance")); }
    Path source(Object p) throws Exception {
        Object value = Reflect.unwrap(Reflect.call(description(p), "getSource"));
        return value == null ? null : ((Path) value).toAbsolutePath().normalize();
    }
    Set<String> dependencies(Object d, boolean optional) throws Exception {
        Set<String> result = new HashSet<>();
        for (Object dep : (Collection<?>) Reflect.call(d, "getDependencies")) if ((boolean) Reflect.call(dep, "isOptional") == optional) result.add(Reflect.call(dep, "getId").toString());
        return result;
    }
    private Object javaLoader() throws Exception {
        return Reflect.create(type("com.velocitypowered.proxy.plugin.loader.java.JavaPluginLoader"), server, Path.of("plugins"));
    }
    Object candidate(Path jar) throws Exception { return Reflect.call(javaLoader(), "loadCandidate", jar); }
    private Set<ClassLoader> loaders() throws Exception { return new HashSet<>((Set<ClassLoader>) Reflect.get(type("com.velocitypowered.proxy.plugin.PluginClassLoader"), "loaders")); }
    Object load(Path jar) throws Exception {
        Set<ClassLoader> previous = loaders();
        Object p = null;
        Object loader = javaLoader();
        try {
            Object d = Reflect.call(loader, "createPluginFromCandidate", Reflect.call(loader, "loadCandidate", jar));
            p = Reflect.create(type("com.velocitypowered.proxy.plugin.loader.VelocityPluginContainer"), d);
            Object module = Reflect.call(loader, "createModule", p);
            Object common = commonModule(p);
            Object modules = Array.newInstance(type("com.google.inject.Module"), 2);
            Array.set(modules, 0, module); Array.set(modules, 1, common);
            Reflect.call(loader, "createPlugin", p, modules);
            Reflect.call(manager, "registerPlugin", p);
            Object main = instance(p);
            Reflect.call(Reflect.call(server, "getEventManager"), "registerInternally", p, main);
            lifecycle(p, "ProxyInitializeEvent");
            return p;
        } catch (Throwable failure) {
            if (p != null && instance(p) != null) {
                try {
                    Reflect.call(manager, "registerPlugin", p);
                    cleanup(p, true);
                    Agent.retire(id(description(p)), instance(p).getClass().getClassLoader());
                } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            } else {
                for (ClassLoader added : loaders()) if (!previous.contains(added)) {
                    closeLoader(added, "loaders");
                    Agent.retire(id(Reflect.call(loader, "loadCandidate", jar)), added);
                }
            }
            throw Reflect.failure(failure);
        }
    }
    private Object commonModule(Object loading) throws Exception {
        Class<?> module = type("com.google.inject.Module");
        return Proxy.newProxyInstance(core, new Class<?>[]{module}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) return switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> "ProxyCtlBindings";
            };
            Object binder = args[0];
            bind(binder, "com.velocitypowered.api.proxy.ProxyServer", server);
            bind(binder, "com.velocitypowered.api.plugin.PluginManager", manager);
            bind(binder, "com.velocitypowered.api.event.EventManager", Reflect.call(server, "getEventManager"));
            bind(binder, "com.velocitypowered.api.command.CommandManager", Reflect.call(server, "getCommandManager"));
            List<Object> containers = new ArrayList<>(plugins()); containers.add(loading);
            for (Object container : containers) {
                Object binding = Reflect.call(binder, "bind", type("com.velocitypowered.api.plugin.PluginContainer"));
                Object annotation = Reflect.call(type("com.google.inject.name.Names"), "named", id(description(container)));
                Reflect.call(Reflect.call(binding, "annotatedWith", annotation), "toInstance", container);
            }
            return null;
        });
    }
    private void bind(Object binder, String name, Object value) throws Exception { Reflect.call(Reflect.call(binder, "bind", type(name)), "toInstance", value); }
    private List<Object> registrations(Object plugin, Class<?> event) throws Exception {
        Object events = Reflect.call(server, "getEventManager");
        return locked(events, "lock", () -> {
            Collection<?> all = event == null ? Reflect.values(Reflect.get(events, "handlersByType")) : (Collection<?>) Reflect.call(Reflect.get(events, "handlersByType"), "get", event);
            List<Object> owned = new ArrayList<>();
            for (Object registration : all) if (Reflect.get(registration, "plugin") == plugin) owned.add(registration);
            Comparator<Object> comparator = (Comparator<Object>) Reflect.get(events.getClass(), "handlerComparator");
            owned.sort(comparator); return owned;
        });
    }
    private void lifecycle(Object p, String name) throws Exception {
        Object event = Reflect.create(type("com.velocitypowered.api.event.proxy." + name));
        for (Object registration : registrations(p, event.getClass())) {
            Object task = Reflect.call(Reflect.get(registration, "handler"), "executeAsync", event);
            if (task == null) continue;
            CompletableFuture<Void> finished = new CompletableFuture<>();
            Object continuation = Proxy.newProxyInstance(core, new Class<?>[]{type("com.velocitypowered.api.event.Continuation")}, (proxy, method, args) -> {
                if (method.getName().equals("resume")) finished.complete(null);
                else if (method.getName().equals("resumeWithException")) finished.completeExceptionally((Throwable) args[0]);
                return null;
            });
            Reflect.call(task, "execute", continuation);
            finished.get(timeout, TimeUnit.SECONDS);
        }
    }
    List<String> commands(Object p) throws Exception {
        Object main = instance(p);
        if (main == null) return List.of();
        ClassLoader loader = main.getClass().getClassLoader();
        Object commands = Reflect.call(server, "getCommandManager");
        return locked(commands, "lock", () -> {
            Set<String> found = new LinkedHashSet<>();
            for (Object alias : (Collection<?>) Reflect.call(commands, "getAliases")) {
                Object meta = Reflect.call(commands, "getCommandMeta", alias);
                Object owner = meta == null ? null : Reflect.call(meta, "getPlugin");
                if (owner == p || owner == main || (loader != core && Reflect.references(owner, loader))) found.add(alias.toString());
            }
            Object root = Reflect.call(Reflect.get(commands, "dispatcher"), "getRoot");
            for (Object node : new ArrayList<>((Collection<?>) Reflect.call(root, "getChildren"))) {
                if (loader != core && nodeOwned(node, loader, Collections.newSetFromMap(new IdentityHashMap<>()))) found.add(Reflect.call(node, "getName").toString());
            }
            return new ArrayList<>(found);
        });
    }
    private boolean nodeOwned(Object node, ClassLoader loader, Set<Object> seen) throws Exception {
        if (!seen.add(node)) return false;
        for (String method : List.of("getCommand", "getRequirement", "getCustomSuggestions", "getRedirectModifier")) {
            try { if (Reflect.references(Reflect.call(node, method), loader)) return true; } catch (NoSuchMethodException ignored) { }
        }
        for (Object child : (Collection<?>) Reflect.call(node, "getChildren")) if (nodeOwned(child, loader, seen)) return true;
        return false;
    }
    int listeners(Object p) throws Exception { return registrations(p, null).size(); }
    int tasks(Object p) throws Exception { return ((Collection<?>) Reflect.call(Reflect.call(server, "getScheduler"), "tasksByPlugin", instance(p))).size(); }
    void cleanup(Object p, boolean lifecycle) throws Exception {
        Object main = instance(p);
        ClassLoader loader = main.getClass().getClassLoader();
        List<Exception> failures = new ArrayList<>();
        if (lifecycle) step(failures, () -> { lifecycle(p, "ProxyShutdownEvent"); return null; });
        step(failures, () -> Reflect.call(Reflect.call(server, "getEventManager"), "unregisterListeners", main));
        step(failures, () -> {
            Object scheduler = Reflect.call(server, "getScheduler");
            for (Object task : new ArrayList<>((Collection<?>) Reflect.call(scheduler, "tasksByPlugin", main))) Reflect.call(task, "cancel");
            return null;
        });
        step(failures, () -> {
            Object commands = Reflect.call(server, "getCommandManager");
            for (String alias : commands(p)) Reflect.call(commands, "unregister", alias);
            return null;
        });
        step(failures, () -> { stopExecutor(p, "service"); return null; });
        step(failures, () -> { stopDedicatedExecutors(loader); return null; });
        step(failures, () -> { checkThreads(loader); return null; });
        step(failures, () -> { checkThreadLocals(loader); return null; });
        step(failures, () -> {
            Object events = Reflect.call(server, "getEventManager");
            for (String cache : List.of("handlersCache", "untargetedMethodHandlers")) {
                Object c = Reflect.optional(events, cache);
                if (c != null) { Reflect.call(c, "invalidateAll"); Reflect.call(c, "cleanUp"); }
            }
            return null;
        });
        if (!failures.isEmpty()) {
            Exception failure = new IllegalStateException("Velocity cleanup incomplete; plugin retained and blocked until restart");
            failures.forEach(failure::addSuppressed); throw failure;
        }
        Reflect.map(manager, "pluginsById").entrySet().removeIf(e -> e.getValue() == p);
        Reflect.map(manager, "pluginInstances").entrySet().removeIf(e -> e.getKey() == main || e.getValue() == p);
        Object extra = Reflect.optional(manager, "plugins");
        if (extra instanceof Set<?> set) set.remove(p);
        closeLoader(loader, "loaders");
        report.append("Ran targeted shutdown, removed commands/listeners/tasks, terminated executor, invalidated handler caches, closed classloader\n");
    }
    private void step(List<Exception> failures, Callable<?> body) {
        try { body.call(); } catch (Throwable t) { failures.add(Reflect.failure(t)); }
    }
}
