package dev.proxyctl;

import java.io.*;
import java.lang.instrument.*;
import java.lang.ref.WeakReference;
import java.net.*;
import java.nio.file.*;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.regex.*;
import org.objectweb.asm.*;

final class Discovery {
    private static volatile WeakReference<Object> server = new WeakReference<>(null);
    public static void capture(Object value) { server = new WeakReference<>(value); }
    static synchronized Object find(Instrumentation instrumentation, Properties request) throws Exception {
        Object existing = server.get();
        if (existing != null) return existing;
        Class<?> velocity = null;
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (type.getName().equals("net.md_5.bungee.api.ProxyServer")) return Reflect.call(type, "getInstance");
            if (type.getName().equals("com.velocitypowered.proxy.VelocityServer")) velocity = type;
        }
        if (velocity == null) throw new IllegalStateException("No supported running proxy in this JVM");
        Class<?> target = velocity;
        ClassFileTransformer transformer = new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader loader, String name, Class<?> redefining, ProtectionDomain domain, byte[] bytes) {
                if (redefining != target) return null;
                ClassReader reader = new ClassReader(bytes);
                ClassWriter writer = new ClassWriter(reader, 0);
                reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                        MethodVisitor original = super.visitMethod(access, name, descriptor, signature, exceptions);
                        if (!Set.of("getConfiguration", "getPlayerCount", "getVersion", "getPluginManager").contains(name)) return original;
                        return new MethodVisitor(Opcodes.ASM9, original) {
                            @Override public void visitCode() {
                                super.visitCode();
                                visitVarInsn(Opcodes.ALOAD, 0);
                                visitMethodInsn(Opcodes.INVOKESTATIC, "dev/proxyctl/Agent", "capture", "(Ljava/lang/Object;)V", false);
                            }
                        };
                    }
                }, 0);
                return writer.toByteArray();
            }
        };
        instrumentation.addTransformer(transformer, true);
        try {
            instrumentation.retransformClasses(target);
            int port = Integer.parseInt(request.getProperty("port", "0"));
            String host = "127.0.0.1";
            if (port == 0) {
                String config = Files.readString(Path.of("velocity.toml"));
                Matcher m = Pattern.compile("(?m)^\\s*bind\\s*=\\s*([\"'])([^\"'\\r\\n]+)\\1").matcher(config);
                if (!m.find()) throw new IllegalStateException("Cannot read bind; use --port");
                String bind = m.group(2);
                port = Integer.parseInt(bind.substring(bind.lastIndexOf(':') + 1));
                String configuredHost = bind.substring(0, bind.lastIndexOf(':'));
                if (!Set.of("0.0.0.0", "::", "[::]").contains(configuredHost)) host = configuredHost;
            }
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 3000);
                socket.setSoTimeout(1000);
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                DataOutputStream packet = new DataOutputStream(body);
                varInt(packet, 0); varInt(packet, -1);
                byte[] hostname = "localhost".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                varInt(packet, hostname.length); packet.write(hostname); packet.writeShort(port); varInt(packet, 1);
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                varInt(out, body.size()); out.write(body.toByteArray()); out.write(new byte[]{1, 0}); out.flush();
                try { socket.getInputStream().read(); } catch (SocketTimeoutException ignored) { }
            }
            long end = System.nanoTime() + 3_000_000_000L;
            while (server.get() == null && System.nanoTime() < end) Thread.sleep(20);
            Object found = server.get();
            if (found == null) throw new IllegalStateException("Velocity discovery timed out; check --port and local status requests");
            return found;
        } finally {
            instrumentation.removeTransformer(transformer);
            instrumentation.retransformClasses(target);
        }
    }
    private static void varInt(DataOutputStream out, int value) throws IOException {
        do { int part = value & 127; value >>>= 7; out.writeByte(value != 0 ? part | 128 : part); } while (value != 0);
    }
}
