package dev.proxyctl;

import java.lang.management.*;
import java.lang.ref.WeakReference;
import java.util.*;

final class RetirementHistory {
    record Retired(String id, WeakReference<ClassLoader> loader, long time, Map<String,Long> collections) {
        boolean survived(Map<String,Long> current) {
            return loader.get() != null && collections.entrySet().stream().anyMatch(e -> current.getOrDefault(e.getKey(), e.getValue()) > e.getValue());
        }
    }
    private final int limit;
    private final ArrayList<Retired> entries = new ArrayList<>();
    RetirementHistory(int limit) { this.limit = limit; }
    static Map<String,Long> oldCollections() {
        Map<String,Long> result = new LinkedHashMap<>();
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            String name = gc.getName().toLowerCase(Locale.ROOT);
            boolean old = name.contains("old") || name.contains("marksweep") || name.contains("mark sweep") || name.contains("major") || name.contains("tenured") || (name.contains("cycles") && (name.contains("zgc") || name.contains("shenandoah")));
            if (old && gc.getCollectionCount() >= 0) result.put(gc.getName(), gc.getCollectionCount());
        }
        return Map.copyOf(result);
    }
    synchronized void requireCapacity(int count) {
        entries.removeIf(r -> r.loader.get() == null);
        if (entries.size() + count > limit) throw new IllegalStateException("REFUSED retired loader tracking limit; no plugin was changed");
    }
    synchronized void add(String id, ClassLoader loader) {
        if (entries.size() >= limit) entries.removeIf(r -> r.loader.get() == null);
        if (entries.size() >= limit) throw new IllegalStateException("Retired loader tracking reservation exhausted");
        entries.add(new Retired(id, new WeakReference<>(loader), System.currentTimeMillis(), oldCollections()));
    }
    synchronized List<Retired> snapshot() { return List.copyOf(entries); }
    synchronized long suspicious(String id) {
        Map<String,Long> current = oldCollections();
        return entries.stream().filter(r -> r.id.equalsIgnoreCase(id) && r.survived(current)).count();
    }
}
