package dev.proxyctl;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class StagedArtifacts {
    private static final Map<Path,Entry> entries = new ConcurrentHashMap<>();
    private static final class Entry {
        final String origin;
        volatile boolean inUse;
        volatile boolean deletable;
        Entry(String origin) { this.origin = origin; }
    }
    static synchronized void register(Properties request) throws IOException {
        if (!request.containsKey("staged")) return;
        Path path = Path.of(request.getProperty("staged")).toAbsolutePath().normalize();
        String candidate = request.getProperty(request.getProperty("op").equals("load") ? "target" : "replacement", "");
        if (!path.equals(Path.of(candidate).toAbsolutePath().normalize())) throw new IOException("Staged artifact differs from candidate");
        verify(path);
        sweep();
        if (entries.size() >= 512) throw new IOException("Staged artifact tracking limit reached; inspect audit before retrying");
        if (entries.putIfAbsent(path, new Entry(request.getProperty("origin"))) != null) throw new IOException("Staged artifact is already registered");
    }
    private static void verify(Path path) throws IOException {
        Path directory = path.getParent();
        if (!path.getFileName().toString().equals("plugin.jar") || directory == null || !directory.getFileName().toString().startsWith("proxyctl-code-") || Files.isSymbolicLink(directory) || Files.isSymbolicLink(path)) throw new IOException("Invalid staged artifact location");
        Path marker = directory.resolve("proxyctl-stage");
        if (Files.isSymbolicLink(marker) || Files.size(marker) > 256 || !Files.readString(marker).equals(Wire.BUILD + "\nplugin.jar\n")) throw new IOException("Invalid staged artifact marker");
    }
    static String origin(Path source) {
        Entry entry = entries.get(source.toAbsolutePath().normalize()); return entry == null ? null : entry.origin;
    }
    static synchronized void using(Path source) { Entry entry = entries.get(source.toAbsolutePath().normalize()); if (entry != null) { entry.inUse = true; entry.deletable = false; } }
    static synchronized void closed(Path source) {
        Entry entry = entries.get(source.toAbsolutePath().normalize());
        if (entry != null) { entry.inUse = false; discard(source); }
    }
    static synchronized void discard(Path source) {
        Path path = source.toAbsolutePath().normalize();
        Entry entry = entries.get(path);
        if (entry == null || entry.inUse) return;
        entry.deletable = true;
        try {
            if (Files.exists(path.getParent(), LinkOption.NOFOLLOW_LINKS)) {
                verify(path);
                Files.deleteIfExists(path);
                Files.deleteIfExists(path.getParent().resolve("proxyctl-stage"));
                Files.deleteIfExists(path.getParent());
            }
            entries.remove(path, entry);
        } catch (IOException ignored) { }
    }
    static synchronized void sweep() { for (Path path : List.copyOf(entries.keySet())) if (entries.get(path).deletable) discard(path); }
    static String report() {
        sweep();
        long active = entries.values().stream().filter(entry -> entry.inUse).count();
        return "Staged plugin artifacts: active=" + active + " pending-cleanup=" + (entries.size() - active) + '\n';
    }
}
