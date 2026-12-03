package dev.proxyctl;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Wire {
    static final String VERSION = "0.3.0-rc.1";
    static final String BUILD = buildId();
    static final String AGENT_BUILD = "dev.proxyctl.agent.build";
    static final String AGENT_PATH = "dev.proxyctl.agent.path";
    static final String ENDPOINT = "dev.proxyctl.control.port";
    static final String CAPABILITY = "dev.proxyctl.control.capability";
    static final int MAX_FRAME = 2_000_000;
    static final int ACK_SECONDS = 5;
    private static String buildId() {
        try (InputStream in = Wire.class.getResourceAsStream("/proxyctl-build.properties")) {
            if (in == null) throw new IllegalStateException("Missing build identity");
            Properties metadata = new Properties(); metadata.load(in);
            return metadata.getProperty("source-sha256");
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
    static byte[] bytes(Properties value) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        if (value.size() > 128) throw new IOException("Too many protocol fields");
        out.writeInt(value.size());
        for (String name : new TreeSet<>(value.stringPropertyNames())) {
            for (String text : List.of(name, value.getProperty(name))) {
                byte[] data = text.getBytes(StandardCharsets.UTF_8);
                if (data.length > MAX_FRAME || buffer.size() + data.length + 4 > MAX_FRAME) throw new IOException("Protocol message too large");
                out.writeInt(data.length); out.write(data);
            }
        }
        return buffer.toByteArray();
    }
    static Properties parse(byte[] value) throws IOException {
        if (value.length > MAX_FRAME) throw new IOException("Invalid protocol message size");
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(value));
        int count = in.readInt();
        if (count < 0 || count > 128) throw new IOException("Invalid protocol field count");
        Properties result = new Properties();
        for (int i = 0; i < count; i++) {
            String[] pair = new String[2];
            for (int part = 0; part < 2; part++) {
                int length = in.readInt();
                if (length < 0 || length > in.available()) throw new IOException("Invalid protocol field size");
                pair[part] = new String(in.readNBytes(length), StandardCharsets.UTF_8);
            }
            if (result.put(pair[0], pair[1]) != null) throw new IOException("Duplicate protocol field");
        }
        if (in.available() != 0) throw new IOException("Trailing protocol bytes");
        return result;
    }
    static void write(OutputStream stream, Properties value) throws IOException {
        byte[] data = bytes(value);
        DataOutputStream out = new DataOutputStream(stream); out.writeInt(data.length); out.write(data); out.flush();
    }
    static Properties read(InputStream stream, int maximum) throws IOException {
        DataInputStream in = new DataInputStream(stream);
        int length = in.readInt();
        if (length < 4 || length > maximum) throw new IOException("Invalid protocol frame size");
        byte[] data = in.readNBytes(length);
        if (data.length != length) throw new EOFException("Truncated protocol frame");
        return parse(data);
    }
    static String encode(Properties value) throws IOException { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(value)); }
    static Properties decode(String value) throws IOException {
        if (value == null || value.length() > MAX_FRAME * 2) throw new IOException("Invalid protocol message size");
        try { return parse(Base64.getUrlDecoder().decode(value)); }
        catch (IllegalArgumentException e) { throw new IOException("Invalid protocol encoding", e); }
    }
    static String json(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> { if (c < 32) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c)); else out.append(c); }
            }
        }
        return out.append('"').toString();
    }
    static Properties response(String status, String report) {
        Properties result = new Properties(); result.setProperty("status", status); result.setProperty("report", report);
        result.setProperty("build", BUILD); return result;
    }
}
