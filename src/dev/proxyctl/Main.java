package dev.proxyctl;

import com.sun.tools.attach.VirtualMachine;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

public final class Main {
    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("help")) {
            System.out.println("proxyctl jvms | <pid> list|inspect <id>|load <jar>|unload <id>|reload <id> [replacement.jar]|audit [--gc] [--port N] [--online] [--timeout N] [--json]");
            System.out.println("External JVM agent. No proxy plugin required. Hot unload is not universally safe. Protected plugins are refused.");
            return;
        }
        if (args[0].equals("jvms")) {
            VirtualMachine.list().forEach(vm -> System.out.println(vm.id() + " " + vm.displayName()));
            return;
        }
        if (args.length < 2 || !args[0].matches("[0-9]+")) throw new IllegalArgumentException("Expected numeric PID and operation; use help");
        Properties request = new Properties();
        request.setProperty("pid", args[0]);
        request.setProperty("op", args[1]);
        request.setProperty("deadline", Long.toString(System.currentTimeMillis() + 90000));
        int positional = 0;
        for (int i = 2; i < args.length; i++) {
            if (Set.of("--gc", "--online", "--json").contains(args[i])) request.setProperty(args[i].substring(2), "true");
            else if (Set.of("--port", "--timeout").contains(args[i])) {
                if (++i == args.length) throw new IllegalArgumentException("Option requires a value");
                request.setProperty(args[i - 1].substring(2), args[i]);
            } else if (args[i].startsWith("--")) throw new IllegalArgumentException("Unknown option " + args[i]);
            else request.setProperty(positional++ == 0 ? "target" : "replacement", args[i]);
        }
        if (positional > 2) throw new IllegalArgumentException("Too many arguments");
        if (request.getProperty("op").equals("load")) request.setProperty("target", Path.of(request.getProperty("target", "")).toRealPath().toString());
        if (request.containsKey("replacement")) request.setProperty("replacement", Path.of(request.getProperty("replacement")).toRealPath().toString());
        Path directory = Files.createTempDirectory("proxyctl-");
        if (Files.getFileStore(directory).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        Path input = directory.resolve("request.properties");
        Path output = directory.resolve("response.properties");
        int exitCode = 0;
        try {
            try (OutputStream out = Files.newOutputStream(input)) { request.store(out, null); }
            Path jar = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
            VirtualMachine vm = VirtualMachine.attach(args[0]);
            try { vm.loadAgent(jar.toString(), input.toString()); } finally { vm.detach(); }
            long end = System.currentTimeMillis() + 90000;
            while (!Files.exists(output) && System.currentTimeMillis() < end) Thread.sleep(100);
            if (!Files.exists(output)) throw new IllegalStateException("No response. Operation may still be running; inspect target before retrying.");
            Properties result = new Properties();
            try (InputStream in = Files.newInputStream(output)) { result.load(in); }
            if (request.getProperty("json", "false").equals("true")) System.out.println("{\"status\":" + json(result.getProperty("status", "ERROR")) + ",\"pid\":" + args[0] + ",\"report\":" + json(result.getProperty("report", "No report")) + "}");
            else System.out.println(result.getProperty("report", "No report"));
            if (!result.getProperty("status", "ERROR").equals("OK")) exitCode = 2;
        } finally {
            Files.deleteIfExists(input);
            Files.deleteIfExists(output);
            Files.deleteIfExists(directory.resolve("response.tmp"));
            Files.deleteIfExists(directory.resolve("timeout.tmp"));
            Files.deleteIfExists(directory);
        }
        if (exitCode != 0) System.exit(exitCode);
    }
    private static String json(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> { if (c < 32) out.append(String.format("\\u%04x", (int) c)); else out.append(c); }
            }
        }
        return out.append('"').toString();
    }
}
