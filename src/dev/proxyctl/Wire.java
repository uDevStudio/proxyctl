package dev.proxyctl;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Wire {
    static final String VERSION = "0.2.0-rc.1";
    static final String BUILD = buildId();
    static final String AGENT_BUILD = "dev.proxyctl.agent.build";
    static final String AGENT_PATH = "dev.proxyctl.agent.path";
    static final String PREFIX = "dev.proxyctl.reply.";
    static final int ACK_SECONDS = 5;
    private static String buildId() {
        try (InputStream in = Wire.class.getResourceAsStream("/proxyctl-build.properties")) {
            if (in == null) throw new IllegalStateException("Missing build identity");
            Properties metadata = new Properties(); metadata.load(in);
            return metadata.getProperty("source-sha256");
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
    static String encode(Properties value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); value.store(out, null);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray());
    }
    static Properties decode(String value) throws IOException {
        if (value == null || value.length() > 2_000_000) throw new IOException("Invalid protocol message size");
        Properties result = new Properties();
        try { result.load(new ByteArrayInputStream(Base64.getUrlDecoder().decode(value))); }
        catch (IllegalArgumentException e) { throw new IOException("Invalid protocol encoding", e); }
        return result;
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
