package dev.proxyctl;

import java.io.*;
import java.lang.instrument.Instrumentation;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

final class Control {
    private static ServerSocket listener;
    private static final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1, body -> thread(body, "ProxyCtl channel deadlines"));
    private static final ThreadPoolExecutor clients = new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8), body -> thread(body, "ProxyCtl channel"), new ThreadPoolExecutor.AbortPolicy());
    private static Thread thread(Runnable body, String name) {
        Thread thread = new Thread(body, name);
        thread.setDaemon(true); thread.setContextClassLoader(ClassLoader.getSystemClassLoader()); return thread;
    }
    static synchronized void start(Instrumentation instrumentation) throws Exception {
        if (listener != null) return;
        Class<?> support = Class.forName("jdk.internal.vm.VMSupport");
        instrumentation.redefineModule(Object.class.getModule(), Set.of(), Map.of(), Map.of("jdk.internal.vm", Set.of(Control.class.getModule())), Set.of(), Map.of());
        java.lang.reflect.Method access = support.getMethod("getAgentProperties"); access.setAccessible(true);
        Properties agentProperties = (Properties) access.invoke(null);
        byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
        String capability = HexFormat.of().formatHex(random);
        ServerSocket server = new ServerSocket();
        try { server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 16); }
        catch (Exception failure) { server.close(); throw failure; }
        deadlines.setRemoveOnCancelPolicy(true);
        clients.allowCoreThreadTimeOut(true);
        listener = server;
        thread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    ScheduledFuture<?> deadline = deadlines.schedule(() -> close(socket), 5, TimeUnit.SECONDS);
                    try { clients.execute(() -> serve(socket, capability, instrumentation, deadline)); }
                    catch (RejectedExecutionException full) { deadline.cancel(false); close(socket); }
                } catch (IOException failure) { if (!server.isClosed()) System.err.println("ProxyCtl local channel accept failed: " + failure.getClass().getSimpleName()); }
            }
        }, "ProxyCtl listener").start();
        agentProperties.setProperty(Wire.CAPABILITY, capability);
        agentProperties.setProperty(Wire.ENDPOINT, Integer.toString(server.getLocalPort()));
    }
    private static void close(Socket socket) { try { socket.close(); } catch (IOException ignored) { } }
    private static void serve(Socket socket, String capability, Instrumentation instrumentation, ScheduledFuture<?> deadline) {
        try (socket) {
            socket.setSoTimeout(5000);
            byte[] authentication = socket.getInputStream().readNBytes(64);
            if (!MessageDigest.isEqual(authentication, capability.getBytes(StandardCharsets.US_ASCII))) return;
            Properties request = Wire.read(socket.getInputStream(), 65_536);
            if (!Wire.BUILD.equals(request.getProperty("build"))) { Wire.write(socket.getOutputStream(), Wire.response("ERROR", "CLI/agent build mismatch; restart the proxy to upgrade")); return; }
            int seconds = Integer.parseInt(request.getProperty("timeout", "60"));
            if (seconds < 1 || seconds > 600) throw new IOException("Invalid operation timeout");
            deadline.cancel(false);
            deadline = deadlines.schedule(() -> close(socket), seconds + 10L, TimeUnit.SECONDS);
            Wire.write(socket.getOutputStream(), Wire.response("ACCEPTED", "Request accepted"));
            Wire.write(socket.getOutputStream(), Agent.execute(request, instrumentation));
        } catch (Exception ignored) {
        } finally { deadline.cancel(false); }
    }
}
