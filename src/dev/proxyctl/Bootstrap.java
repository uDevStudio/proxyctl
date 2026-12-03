package dev.proxyctl;

import java.lang.instrument.*;
import java.nio.file.*;
import java.util.jar.*;

public final class Bootstrap {
    public static synchronized void agentmain(String argument, Instrumentation instrumentation) throws Exception {
        if (!Wire.BUILD.equals(argument)) throw new IllegalStateException("CLI/agent build mismatch; restart the proxy to upgrade");
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (!type.getName().equals("dev.proxyctl.Agent")) continue;
            try {
                if (!Wire.BUILD.equals(type.getDeclaredField("BUILD_ID").get(null))) throw new IllegalStateException("different build");
            } catch (ReflectiveOperationException | IllegalStateException failure) {
                System.setProperty(Wire.AGENT_BUILD, "legacy");
                throw new IllegalStateException("An incompatible or legacy ProxyCtl agent is already installed; restart the proxy to upgrade");
            }
        }
        Path artifact = Path.of(Bootstrap.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (JarFile jar = new JarFile(artifact.toFile())) {
            for (JarEntry entry : java.util.Collections.list(jar.entries())) {
                String name = entry.getName();
                if (name.startsWith("dev/proxyctl/") && name.endsWith(".class")) Class.forName(name.substring(0, name.length() - 6).replace('/', '.'), false, Bootstrap.class.getClassLoader());
            }
        }
        Control.start(instrumentation);
        System.setProperty(Wire.AGENT_PATH, artifact.toString());
        System.setProperty(Wire.AGENT_BUILD, Wire.BUILD);
    }
}
