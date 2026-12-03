package dev.proxyctl;

import com.sun.tools.attach.VirtualMachine;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public final class TransportChecks {
    private static String capability;
    private static int port;
    private static String pid;
    private static Properties properties;
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static Socket connect() throws Exception {
        Socket socket = new Socket(); socket.connect(new InetSocketAddress("127.0.0.1", port), 3000); socket.setSoTimeout(10000); return socket;
    }
    private static Properties request(String operation, String target) {
        Properties value = new Properties(); value.setProperty("build", Wire.BUILD); value.setProperty("op", operation); value.setProperty("timeout", "10");
        if (target != null) value.setProperty("target", target); return value;
    }
    private static Properties exchange(Properties request) throws Exception {
        try (Socket socket = connect()) {
            socket.getOutputStream().write(capability.getBytes(StandardCharsets.US_ASCII)); Wire.write(socket.getOutputStream(), request);
            Properties result = Wire.read(socket.getInputStream(), Wire.MAX_FRAME);
            if (result.getProperty("status").equals("ACCEPTED")) result = Wire.read(socket.getInputStream(), Wire.MAX_FRAME);
            return result;
        }
    }
    private static String cli(String... arguments) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(); PrintStream previous = System.out;
        try (PrintStream output = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
            System.setOut(output);
            String[] command = new String[arguments.length + 1]; command[0] = pid; System.arraycopy(arguments, 0, command, 1, arguments.length);
            Main.main(command);
        } finally { System.setOut(previous); }
        return buffer.toString(StandardCharsets.UTF_8);
    }
    private static String stage(Path origin) throws Exception { return new TargetSpace(pid, properties).stage(origin, "plugin.jar"); }
    private static Properties staged(String path, Path origin) throws Exception {
        Properties value = request("load", path); value.setProperty("staged", path); value.setProperty("origin", origin.toString()); value.setProperty("validated-sha256", JarChecks.validate(origin)); return value;
    }
    public static void main(String[] args) throws Exception {
        pid = args[0];
        cli("list");
        VirtualMachine vm = VirtualMachine.attach(pid);
        try {
            properties = vm.getSystemProperties();
            require(!properties.containsKey(Wire.CAPABILITY), "Capability must not appear in public system properties/JMX Runtime");
            Properties channel = vm.getAgentProperties();
            port = Integer.parseInt(channel.getProperty(Wire.ENDPOINT)); capability = channel.getProperty(Wire.CAPABILITY);
        } finally { vm.detach(); }
        if (args[1].equals("repeat")) {
            int count = Integer.parseInt(args[2]);
            for (int i = 0; i < count; i++) require(cli("list").contains("Proxy:"), "Repeated actual CLI request");
            System.out.println("Repeated actual CLI operations: " + count); return;
        }
        if (args[1].equals("security")) {
            try (Socket socket = connect()) {
                socket.getOutputStream().write("0".repeat(64).getBytes(StandardCharsets.US_ASCII)); socket.getOutputStream().flush();
                require(socket.getInputStream().read() == -1, "Unauthenticated connection must close");
            }
            for (int length : new int[]{-1, 0, 65_537, Integer.MAX_VALUE}) {
                try (Socket socket = connect()) {
                    socket.getOutputStream().write(capability.getBytes(StandardCharsets.US_ASCII)); new DataOutputStream(socket.getOutputStream()).writeInt(length);
                    require(socket.getInputStream().read() == -1, "Malformed frame must close");
                }
            }
            try (Socket socket = connect()) {
                long began = System.nanoTime(); socket.getOutputStream().write('x'); socket.getOutputStream().flush();
                require(socket.getInputStream().read() == -1, "Incomplete authentication must expire");
                require((System.nanoTime() - began) / 1e9 < 8, "Authentication absolute deadline");
            }
            Properties mismatch = request("load", "missing"); mismatch.setProperty("build", "0".repeat(64));
            require(exchange(mismatch).getProperty("status").equals("ERROR"), "Build mismatch refusal");
            Properties large = request("list", null); large.setProperty("unicode", "\u0416".repeat(8000));
            require(exchange(large).getProperty("status").equals("OK"), "Long Unicode frame");
            require(cli("list").contains("Proxy:"), "Invalid connections leave channel operational");
            System.out.println("Authentication, build checks, malformed frames, idle deadline and long Unicode: PASS"); return;
        }
        if (args[1].equals("staging")) {
            Path directory = Path.of(args[2]); Files.createDirectories(directory);
            Path origin = directory.resolve("origin.jar"); Files.copy(Path.of(args[3]), origin, StandardCopyOption.REPLACE_EXISTING);
            String path = stage(origin); Properties result = exchange(staged(path, origin));
            require(result.getProperty("status").equals("OK"), result.toString());
            require(Files.exists(Path.of(path)), "Staged JAR must remain while loaded");
            String refused = stage(origin); result = exchange(staged(refused, origin));
            require(result.getProperty("status").equals("ERROR"), "Duplicate must be refused");
            require(!Files.exists(Path.of(refused).getParent()), "Refused staging must be removed");
            Files.copy(Path.of(args[4]), origin, StandardCopyOption.REPLACE_EXISTING);
            String reloaded = cli("reload", "fixture");
            require(reloaded.contains(JarChecks.sha(origin)), "Implicit reload must use current origin");
            require(!Files.exists(Path.of(path).getParent()), "Retired staging must be removed");
            cli("unload", "fixture");
            require(cli("audit", "--gc").contains("active=0 pending-cleanup=0"), "No staged plugin residue");
            String failed = stage(Path.of(args[5])); result = exchange(staged(failed, Path.of(args[5])));
            require(result.getProperty("status").equals("ERROR"), "Constructor failure expected");
            require(!Files.exists(Path.of(failed).getParent()), "Failed constructor staging must be removed");
            System.out.println("Origin reload, live-stage retention, refusal/failure/unload cleanup: PASS"); return;
        }
        if (args[1].equals("delete-agent")) {
            Path path = Path.of(properties.getProperty(Wire.AGENT_PATH));
            try { Files.delete(path); }
            catch (FileSystemException locked) {
                if (!System.getProperty("os.name").startsWith("Windows") || !Files.exists(path)) throw locked;
                System.out.println("Agent artifact is protected by Windows open-file semantics; channel remains usable");
            }
            require(cli("list").contains("Proxy:"), "Agent file removal must not require reinstallation");
            cli("load", args[2]); cli("reload", "fixture"); cli("unload", "fixture");
            System.out.println("Commands after agent-file deletion attempt: PASS"); return;
        }
        throw new IllegalArgumentException("Unknown transport test mode");
    }
}
