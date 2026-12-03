package dev.proxyctl;

import java.lang.management.*;
import java.lang.ref.WeakReference;
import java.util.*;

final class RetirementHistory {
    static final class Retired {
        private final String id;
        private final WeakReference<ClassLoader> loader;
        private final long time;
        private final long sequence;
        private volatile boolean confirmed;
        Retired(String id, ClassLoader loader, long sequence) {
            this.id = id; this.loader = new WeakReference<>(loader); time = System.currentTimeMillis(); this.sequence = sequence;
        }
        String id() { return id; }
        WeakReference<ClassLoader> loader() { return loader; }
        long time() { return time; }
        boolean confirmed() { return confirmed; }
    }
    private long sequence;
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
        entries.add(new Retired(id, loader, ++sequence));
    }
    synchronized List<Retired> snapshot() { return List.copyOf(entries); }
    synchronized long probe() { return sequence; }
    synchronized void confirm(long cutoff) {
        for (Retired entry : entries) if (entry.sequence <= cutoff) entry.confirmed = entry.loader.get() != null;
    }
}
