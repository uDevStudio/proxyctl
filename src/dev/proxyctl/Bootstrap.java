package dev.proxyctl;

import java.lang.instrument.*;
import java.util.*;

public final class Bootstrap {
    private static final java.util.concurrent.ConcurrentMap<String,Long> pending = new java.util.concurrent.ConcurrentHashMap<>();
    public static void agentmain(String argument, Instrumentation instrumentation) throws Exception {
        Properties request = Wire.decode(argument);
        String token = request.getProperty("token", "");
        if (!token.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid request token");
        String key = Wire.PREFIX + token;
        if (request.getProperty("op", "").equals("forget")) { System.clearProperty(key); pending.remove(token); return; }
        long cutoff = System.currentTimeMillis() - 900_000;
        pending.forEach((previous, created) -> { if (created < cutoff && pending.remove(previous, created)) System.clearProperty(Wire.PREFIX + previous); });
        if (pending.size() >= 128) throw new IllegalStateException("Too many unacknowledged reply channels");
        pending.put(token, System.currentTimeMillis());
        if (!Wire.BUILD.equals(request.getProperty("build"))) {
            System.setProperty(key, Wire.encode(Wire.response("ERROR", "CLI/agent build mismatch; restart the proxy before upgrading the installed agent"))); return;
        }
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (!type.getName().equals("dev.proxyctl.Agent")) continue;
            try {
                if (!Wire.BUILD.equals(type.getDeclaredField("BUILD_ID").get(null))) throw new IllegalStateException("different build");
            } catch (ReflectiveOperationException | IllegalStateException failure) {
                System.setProperty(Wire.AGENT_BUILD, "legacy");
                System.setProperty(key, Wire.encode(Wire.response("ERROR", "An incompatible or legacy ProxyCtl agent is already installed; restart the proxy to upgrade"))); return;
            }
        }
        System.setProperty(Wire.AGENT_BUILD, Wire.BUILD);
        System.setProperty(Wire.AGENT_PATH, java.nio.file.Path.of(Bootstrap.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        System.setProperty(key, Wire.encode(Wire.response("ACCEPTED", "Request accepted")));
        Agent.submit(request, instrumentation);
    }
}
