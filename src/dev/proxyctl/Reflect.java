package dev.proxyctl;

import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;

final class Reflect {
    static Field field(Class<?> type, String name) throws Exception {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try { Field f = c.getDeclaredField(name); f.setAccessible(true); return f; }
            catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }
    static Object get(Object target, String name) throws Exception {
        return field(target instanceof Class<?> c ? c : target.getClass(), name).get(target instanceof Class<?> ? null : target);
    }
    static Object optional(Object target, String name) {
        try { return get(target, name); } catch (Exception e) { return null; }
    }
    static Method method(Class<?> type, String name, Object... args) throws Exception {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
                boolean matches = true;
                for (int i = 0; i < args.length; i++) if (args[i] != null && !box(m.getParameterTypes()[i]).isInstance(args[i])) matches = false;
                if (matches) { m.setAccessible(true); return m; }
            }
        }
        for (Method m : type.getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            boolean matches = true;
            for (int i = 0; i < args.length; i++) if (args[i] != null && !box(m.getParameterTypes()[i]).isInstance(args[i])) matches = false;
            if (matches) { m.setAccessible(true); return m; }
        }
        throw new NoSuchMethodException(type.getName() + "." + name + "/" + args.length);
    }
    static Class<?> box(Class<?> c) {
        if (c == int.class) return Integer.class;
        if (c == boolean.class) return Boolean.class;
        if (c == long.class) return Long.class;
        return c;
    }
    static Object call(Object target, String name, Object... args) throws Exception {
        try { return method(target instanceof Class<?> c ? c : target.getClass(), name, args).invoke(target instanceof Class<?> ? null : target, args); }
        catch (InvocationTargetException e) { throw failure(e.getCause()); }
    }
    static Exception failure(Throwable t) { return t instanceof Exception e ? e : new Exception(t); }
    static Object create(Class<?> type, Object... args) throws Exception {
        for (Constructor<?> c : type.getDeclaredConstructors()) {
            if (c.getParameterCount() != args.length) continue;
            boolean matches = true;
            for (int i = 0; i < args.length; i++) if (args[i] != null && !box(c.getParameterTypes()[i]).isInstance(args[i])) matches = false;
            if (matches) {
                c.setAccessible(true);
                try { return c.newInstance(args); } catch (InvocationTargetException e) { throw failure(e.getCause()); }
            }
        }
        throw new NoSuchMethodException(type.getName() + " constructor");
    }
    static Collection<?> values(Object multimap) throws Exception { return (Collection<?>) call(multimap, "values"); }
    static Map<Object,Object> map(Object target, String field) throws Exception { return (Map<Object,Object>) get(target, field); }
    static Object unwrap(Object value) { return value instanceof Optional<?> o ? o.orElse(null) : value; }
    static void await(Object result, int seconds) throws Exception {
        if (result instanceof Future<?> f) f.get(seconds, TimeUnit.SECONDS);
    }
    static boolean references(Object value, ClassLoader loader, int depth, Set<Object> seen) throws Exception {
        if (value == null || depth < 0 || !seen.add(value)) return false;
        if (value.getClass().getClassLoader() == loader || value == loader) return true;
        if (value instanceof Class<?> c) return c.getClassLoader() == loader;
        if (value instanceof ClassLoader) return false;
        String name = value.getClass().getName();
        if (!(value.getClass().isSynthetic() || name.contains(".command.") || name.contains(".scheduler.") || name.contains(".event.") || name.contains(".plugin."))) return false;
        for (Class<?> c = value.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive() || !f.trySetAccessible()) continue;
                if (references(f.get(value), loader, depth - 1, seen)) return true;
            }
        }
        return false;
    }
    static boolean references(Object value, ClassLoader loader) throws Exception {
        return references(value, loader, 5, Collections.newSetFromMap(new IdentityHashMap<>()));
    }
}
