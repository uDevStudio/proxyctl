package dev.proxyctl;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

final class TargetSpace {
    final Path root;
    final Path temporary;
    final Integer uid;
    final Integer gid;
    TargetSpace(String pid, Properties properties) throws Exception {
        Path proc = Path.of("/proc", pid);
        root = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("linux") && Files.isDirectory(proc.resolve("root")) ? proc.resolve("root") : null;
        Path declared = Path.of(properties.getProperty("java.io.tmpdir"));
        temporary = declared.isAbsolute() ? declared : Path.of(properties.getProperty("user.dir")).resolve(declared);
        uid = root == null ? null : (Integer) Files.getAttribute(proc, "unix:uid");
        gid = root == null ? null : (Integer) Files.getAttribute(proc, "unix:gid");
    }
    Path visible(Path target) {
        if (root == null) return target;
        if (!target.isAbsolute()) throw new IllegalArgumentException("Target path must be absolute");
        return root.resolve(target.toString().substring(1));
    }
    private void ownership(Path path, boolean directory) throws Exception {
        if (uid == null) return;
        int owner = (Integer) Files.getAttribute(path, "unix:uid");
        int group = (Integer) Files.getAttribute(path, "unix:gid");
        if (owner != uid) Files.setAttribute(path, "unix:uid", uid);
        if (group != gid) Files.setAttribute(path, "unix:gid", gid);
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
    }
    String stage(Path source, String name) throws Exception {
        Path hostTemporary = visible(temporary);
        if (!Files.isDirectory(hostTemporary)) throw new IOException("Target java.io.tmpdir is not accessible from the CLI: " + hostTemporary);
        Path directory = Files.createTempDirectory(hostTemporary, "proxyctl-code-");
        Path destination = directory.resolve(name);
        try {
            Files.copy(source, destination);
            Path marker = directory.resolve("proxyctl-stage");
            Files.writeString(marker, Wire.BUILD + "\n" + name + "\n");
            ownership(marker, false);
            ownership(destination, false);
            ownership(directory, true);
            if (!JarChecks.sha(source).equals(JarChecks.sha(destination))) throw new IOException("Staged artifact hash mismatch");
            return temporary.resolve(directory.getFileName()).resolve(name).toString();
        } catch (Exception failure) {
            Files.deleteIfExists(destination); Files.deleteIfExists(directory.resolve("proxyctl-stage")); Files.deleteIfExists(directory); throw failure;
        }
    }
    String pluginPath(Path local, boolean alreadyTargetPath) throws Exception {
        if (alreadyTargetPath) return local.toString();
        if (uid != null && !uid.equals(Files.getAttribute(Path.of("/proc/self"), "unix:uid"))) return stage(local, "plugin.jar");
        Path targetVisible = visible(local);
        try { if (Files.isRegularFile(targetVisible) && Files.isSameFile(local, targetVisible)) return local.toString(); }
        catch (IOException ignored) { }
        return stage(local, "plugin.jar");
    }
}
