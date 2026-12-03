package dev.proxyctl;

import com.sun.tools.attach.VirtualMachine;
import java.io.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.TimeUnit;

public final class Main {
    public static void main(String[] args) {
        int code = 0;
        Cli cli = null;
        try {
            cli = Cli.parse(args);
            if (cli.op().equals("help")) {
                System.out.println("ProxyCtl " + Wire.VERSION + "\nproxyctl jvms | <pid> list|inspect <id>|load <jar>|unload <id>|reload <id> [replacement.jar]|audit [--gc] [--port N] [--online] [--timeout 1..600] [--json]");
                System.out.println("--timeout is one total operation deadline in seconds (default 60). No proxy management plugin is required.");
                return;
            }
            if (cli.op().equals("jvms")) { VirtualMachine.list().forEach(vm -> System.out.println(vm.id() + " " + vm.displayName())); return; }
            Properties request = cli.request();
            Path localJar = null;
            String digest = null;
            if (cli.op().equals("load") || request.containsKey("replacement")) {
                localJar = Path.of(request.getProperty(cli.op().equals("load") ? "target" : "replacement")).toRealPath();
                digest = JarChecks.validate(localJar);
            }
            try (Session session = new Session(cli.pid())) {
                if (cli.op().equals("reload") && localJar == null) {
                    Properties lookup = new Properties(); lookup.putAll(request); lookup.setProperty("op", "resolve");
                    Properties resolved = session.exchange(lookup);
                    if (!resolved.getProperty("status").equals("OK")) { output(cli, resolved); code = 2; }
                    else {
                        Path target = Path.of(resolved.getProperty("source"));
                        digest = JarChecks.validate(session.space.visible(target));
                        request.setProperty("replacement", target.toString());
                        request.setProperty("generation", resolved.getProperty("generation"));
                    }
                }
                if (code == 0) {
                    if (localJar != null) {
                        String targetPath = session.space.pluginPath(localJar, false);
                        request.setProperty(cli.op().equals("load") ? "target" : "replacement", targetPath);
                    }
                    if (digest != null) request.setProperty("validated-sha256", digest);
                    Properties result = session.exchange(request);
                    output(cli, result);
                    if (!result.getProperty("status", "ERROR").equals("OK")) code = 2;
                }
            }
        } catch (Exception failure) {
            String message = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            if (cli != null) output(cli, Wire.response("ERROR", message));
            else if (Arrays.asList(args).contains("--json")) System.out.println("{\"status\":\"ERROR\",\"report\":" + Wire.json(message) + "}");
            else System.err.println("ERROR: " + message);
            code = 2;
        }
        if (code != 0) System.exit(code);
    }
    private static void output(Cli cli, Properties result) {
        if (cli.request().getProperty("json", "false").equals("true")) System.out.println("{\"status\":" + Wire.json(result.getProperty("status", "ERROR")) + ",\"pid\":" + cli.pid() + ",\"report\":" + Wire.json(result.getProperty("report", "No report")) + "}");
        else System.out.println(result.getProperty("report", "No report"));
    }
    private static final class Session implements AutoCloseable {
        final VirtualMachine vm;
        final TargetSpace space;
        final String agentPath;
        Session(String pid) throws Exception {
            vm = VirtualMachine.attach(pid);
            try {
                Properties properties = vm.getSystemProperties();
                String installed = properties.getProperty(Wire.AGENT_BUILD);
                if (installed != null && !installed.equals(Wire.BUILD)) throw new IllegalStateException("CLI/agent build mismatch: installed=" + installed + ", CLI=" + Wire.BUILD + "; restart the proxy to upgrade");
                space = new TargetSpace(pid, properties);
                agentPath = installed == null ? space.stage(Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath(), "proxyctl.jar") : properties.getProperty(Wire.AGENT_PATH);
                if (agentPath == null) throw new IllegalStateException("Installed agent has no artifact path; restart the proxy");
            } catch (Exception failure) { vm.detach(); throw failure; }
        }
        Properties exchange(Properties options) throws Exception {
            Properties request = new Properties(); request.putAll(options);
            byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
            String token = HexFormat.of().formatHex(random);
            request.setProperty("token", token); request.setProperty("build", Wire.BUILD);
            String key = Wire.PREFIX + token;
            int seconds = Integer.parseInt(request.getProperty("timeout", "60"));
            long acknowledgedBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(Wire.ACK_SECONDS);
            boolean acknowledged = false;
            try {
                vm.loadAgent(agentPath, Wire.encode(request));
                long completedBy = 0;
                while (true) {
                    String encoded = vm.getSystemProperties().getProperty(key);
                    if (encoded != null) {
                        Properties reply = Wire.decode(encoded);
                        if (!Wire.BUILD.equals(reply.getProperty("build"))) throw new IllegalStateException("Agent response build mismatch");
                        if (!reply.getProperty("status", "").equals("ACCEPTED")) return reply;
                        if (!acknowledged) { acknowledged = true; completedBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds + 5L); }
                    }
                    if (!acknowledged && System.nanoTime() > acknowledgedBy) throw new IOException("Agent did not acknowledge within 5 seconds; an incompatible legacy agent or failed bootstrap may be installed. Inspect the target log before retrying");
                    if (acknowledged && System.nanoTime() > completedBy) throw new IOException("Agent stopped responding after acceptance; a callback may still be running. Use list or inspect before retrying");
                    Thread.sleep(100);
                }
            } finally {
                Properties forget = new Properties(); forget.setProperty("op", "forget"); forget.setProperty("token", token); forget.setProperty("build", Wire.BUILD);
                try { vm.loadAgent(agentPath, Wire.encode(forget)); } catch (Exception ignored) { }
            }
        }
        public void close() throws IOException { vm.detach(); }
    }
}
