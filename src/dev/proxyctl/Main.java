package dev.proxyctl;

import com.sun.tools.attach.VirtualMachine;
import java.io.*;
import java.nio.file.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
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
                        if (resolved.containsKey("origin")) {
                            try { localJar = Path.of(resolved.getProperty("origin")).toRealPath(); }
                            catch (IOException failure) { throw new IOException("Original plugin JAR is unavailable to this CLI: " + resolved.getProperty("origin") + "; supply an explicit replacement JAR", failure); }
                            digest = JarChecks.validate(localJar);
                        } else {
                            Path target = Path.of(resolved.getProperty("source"));
                            digest = JarChecks.validate(session.space.visible(target));
                            request.setProperty("replacement", target.toString());
                        }
                        request.setProperty("generation", resolved.getProperty("generation"));
                    }
                }
                if (code == 0) {
                    if (localJar != null) {
                        String targetPath = session.space.pluginPath(localJar, false);
                        request.setProperty(cli.op().equals("load") ? "target" : "replacement", targetPath);
                        request.setProperty("origin", localJar.toString());
                        if (!targetPath.equals(localJar.toString())) request.setProperty("staged", targetPath);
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
        final int port;
        final String capability;
        Session(String pid) throws Exception {
            vm = VirtualMachine.attach(pid);
            try {
                Properties properties = vm.getSystemProperties();
                String installed = properties.getProperty(Wire.AGENT_BUILD);
                if (installed != null && !installed.equals(Wire.BUILD)) throw new IllegalStateException("CLI/agent build mismatch: installed=" + installed + ", CLI=" + Wire.BUILD + "; restart the proxy to upgrade");
                space = new TargetSpace(pid, properties);
                if (installed == null) {
                    String agentPath = space.stage(Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath(), "proxyctl.jar");
                    if (agentPath.getBytes(StandardCharsets.UTF_8).length + 1 + Wire.BUILD.length() > 1024) throw new IOException("Staged agent path exceeds the portable Attach limit; use a shorter target java.io.tmpdir");
                    try { vm.loadAgent(agentPath, Wire.BUILD); }
                    catch (Exception failure) {
                        if ("legacy".equals(vm.getSystemProperties().getProperty(Wire.AGENT_BUILD))) throw new IllegalStateException("An incompatible legacy agent is installed; restart the proxy to upgrade", failure);
                        throw failure;
                    }
                    properties = vm.getSystemProperties();
                    if (!Wire.BUILD.equals(properties.getProperty(Wire.AGENT_BUILD))) throw new IOException("Agent installation did not publish the matching build");
                }
                Properties channel = vm.getAgentProperties();
                port = Integer.parseInt(channel.getProperty(Wire.ENDPOINT, "0"));
                capability = channel.getProperty(Wire.CAPABILITY, "");
                if (port < 1 || port > 65535 || !capability.matches("[0-9a-f]{64}")) throw new IOException("Installed agent has no valid local channel; inspect the target log");
            } catch (Exception failure) { vm.detach(); throw failure; }
        }
        Properties exchange(Properties options) throws Exception {
            Properties request = new Properties(); request.putAll(options); request.setProperty("build", Wire.BUILD);
            int seconds = Integer.parseInt(request.getProperty("timeout", "60"));
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 5000);
                socket.setSoTimeout(5000);
                socket.getOutputStream().write(capability.getBytes(StandardCharsets.US_ASCII));
                Wire.write(socket.getOutputStream(), request);
                Properties reply = Wire.read(socket.getInputStream(), Wire.MAX_FRAME);
                if (!Wire.BUILD.equals(reply.getProperty("build"))) throw new IOException("Agent response build mismatch");
                if (!reply.getProperty("status", "").equals("ACCEPTED")) return reply;
                socket.setSoTimeout((seconds + 5) * 1000);
                reply = Wire.read(socket.getInputStream(), Wire.MAX_FRAME);
                if (!Wire.BUILD.equals(reply.getProperty("build"))) throw new IOException("Agent response build mismatch");
                return reply;
            } catch (SocketTimeoutException failure) { throw new IOException("Local agent channel timed out; a callback may still be running. Use list or inspect before retrying", failure); }
        }
        public void close() throws IOException { vm.detach(); }
    }
}
