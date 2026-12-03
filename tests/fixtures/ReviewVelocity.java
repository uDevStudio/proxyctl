package fixture;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class ReviewVelocity {
    private final Path directory;
    private final String mode;
    private final ClassLoader core;
    private volatile boolean running = true;
    private Thread child;
    @Inject public ReviewVelocity(@DataDirectory Path directory, ProxyServer server) throws Exception {
        this.directory = directory;
        core = server.getClass().getClassLoader();
        Properties config = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/review.properties")) { config.load(in); }
        mode = config.getProperty("mode");
        Files.createDirectories(directory);
        mark("constructor daemon=" + Thread.currentThread().isDaemon() + " tccl=" + (Thread.currentThread().getContextClassLoader() == core));
    }
    private void mark(String message) throws IOException {
        Files.writeString(directory.resolve("events.txt"), message + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
    @Subscribe public void initialize(ProxyInitializeEvent event) throws Exception {
        mark("initialize " + mode);
        if (mode.equals("slow")) Thread.sleep(800);
        if (mode.equals("init-hang")) {
            long end = System.nanoTime() + 5_000_000_000L;
            while (System.nanoTime() < end) try { Thread.sleep(100); } catch (InterruptedException ignored) { }
        }
        if (mode.equals("context")) {
            child = new Thread(() -> {
                try { mark("child daemon=" + Thread.currentThread().isDaemon() + " tccl=" + (Thread.currentThread().getContextClassLoader() == core)); }
                catch (IOException failure) { throw new UncheckedIOException(failure); }
                while (running) try { Thread.sleep(50); } catch (InterruptedException ignored) { }
            }, "Review inherited context");
            child.start();
        }
    }
    @Subscribe(order = PostOrder.LAST, async = true) public void ping(ProxyPingEvent event) {
        if (mode.equals("tccl")) Thread.currentThread().setContextClassLoader(getClass().getClassLoader());
    }
    @Subscribe(order = PostOrder.FIRST) public void first(ProxyShutdownEvent event) throws Exception {
        mark("shutdown-first " + mode);
        running = false;
        if (child != null) { child.interrupt(); child.join(1000); }
        if (mode.equals("slow")) Thread.sleep(2000);
    }
    @Subscribe(order = PostOrder.LAST) public void second(ProxyShutdownEvent event) throws Exception {
        mark("shutdown-second " + mode);
        if (mode.equals("slow")) Thread.sleep(2000);
    }
}
