package dev.proxyctl;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.*;

final class JarChecks {
    static final long MAX_JAR = 256L * 1024 * 1024;
    static final long MAX_EXPANDED = 512L * 1024 * 1024;
    static String sha(Path jar) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(jar)) { byte[] buffer = new byte[65536]; int n; while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n); }
        return HexFormat.of().formatHex(digest.digest());
    }
    static String validate(Path jar) throws Exception {
        if (!Files.isRegularFile(jar) || Files.size(jar) > MAX_JAR) throw new IllegalArgumentException("Invalid or oversized plugin JAR");
        try (JarFile file = new JarFile(jar.toFile(), true)) {
            if (file.getJarEntry("velocity-plugin.json") == null && file.getJarEntry("bungee.yml") == null && file.getJarEntry("plugin.yml") == null) throw new IllegalArgumentException("No proxy plugin descriptor in JAR");
            byte[] buffer = new byte[65536]; long total = 0;
            Enumeration<JarEntry> entries = file.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                if (entry.getSize() > MAX_EXPANDED - total) throw new IOException("Expanded JAR exceeds limit");
                if (Set.of("velocity-plugin.json", "bungee.yml", "plugin.yml").contains(entry.getName()) && entry.getSize() > 1048576) throw new IOException("Descriptor too large");
                try (InputStream in = file.getInputStream(entry)) {
                    int count; while ((count = in.read(buffer)) != -1) { total += count; if (total > MAX_EXPANDED) throw new IOException("Expanded JAR exceeds limit"); }
                }
            }
        }
        return sha(jar);
    }
    static String descriptor(Path jar, String name) throws Exception {
        try (JarFile file = new JarFile(jar.toFile())) {
            JarEntry entry = file.getJarEntry(name);
            if (entry == null || entry.getSize() > 1048576) throw new IOException("Missing or oversized " + name);
            try (InputStream in = file.getInputStream(entry)) {
                byte[] data = in.readNBytes(1048577);
                if (data.length > 1048576) throw new IOException("Descriptor too large");
                return new String(data, StandardCharsets.UTF_8);
            }
        }
    }
}
