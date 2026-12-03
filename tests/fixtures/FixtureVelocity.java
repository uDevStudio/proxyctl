package fixture;

import com.google.inject.Inject;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import net.kyori.adventure.text.Component;

public final class FixtureVelocity {
    private final ProxyServer server;
    private final Path directory;
    private final Properties config = new Properties();
    private final AtomicLong ticks = new AtomicLong();
    private final AtomicLong pings = new AtomicLong();
    private final MinecraftChannelIdentifier channel = MinecraftChannelIdentifier.create("fixture", "test");
    private ScheduledExecutorService dedicated;
    private Thread worker;
    private volatile boolean running = true;
    private ServerSocket socket;
    private OutputStream file;
    private ByteBuffer buffer;
    @Inject public FixtureVelocity(ProxyServer server, @DataDirectory Path directory) throws Exception {
        this.server = server;
        this.directory = directory;
        try (InputStream in = getClass().getResourceAsStream("/fixture.properties")) { config.load(in); }
        if (mode().equals("constructor-failure")) throw new IllegalStateException("Fixture constructor failure");
    }
    private String mode() { return config.getProperty("mode", "normal"); }
    @Subscribe public EventTask initialize(ProxyInitializeEvent event) throws Exception {
        Files.createDirectories(directory);
        file = Files.newOutputStream(directory.resolve("resource.bin"));
        buffer = ByteBuffer.allocateDirect(4096);
        socket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        server.getChannelRegistrar().register(channel);
        server.getCommandManager().register(server.getCommandManager().metaBuilder("fixture").aliases("fx").plugin(this).build(), (SimpleCommand) invocation -> {
            try {
                String state = config.getProperty("version") + ":ticks=" + ticks.get() + ":pings=" + pings.get() + ":port=" + socket.getLocalPort();
                Files.writeString(directory.resolve("state.txt"), state);
                invocation.source().sendMessage(Component.text(state));
            } catch (IOException e) { throw new UncheckedIOException(e); }
        });
        server.getEventManager().register(this, new ExtraListener());
        server.getScheduler().buildTask(this, () -> ticks.incrementAndGet()).repeat(10, TimeUnit.MILLISECONDS).schedule();
        dedicated = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "Fixture dedicated"); t.setDaemon(true); return t; });
        dedicated.scheduleAtFixedRate(() -> ticks.incrementAndGet(), 0, 10, TimeUnit.MILLISECONDS);
        worker = new Thread(() -> {
            while (running) {
                try { Thread.sleep(20); } catch (InterruptedException e) { if (!running) return; }
            }
        }, "Fixture raw thread");
        worker.setDaemon(true);
        worker.setContextClassLoader(getClass().getClassLoader());
        worker.start();
        if (mode().equals("initialize-failure")) throw new IllegalStateException("Fixture initialization failure");
        return EventTask.withContinuation(continuation -> CompletableFuture.runAsync(continuation::resume));
    }
    @Subscribe public void ping(ProxyPingEvent event) {
        pings.incrementAndGet();
        event.setPing(event.getPing().asBuilder().description(Component.text("fixture-" + config.getProperty("version"))).build());
    }
    @Subscribe public EventTask shutdown(ProxyShutdownEvent event) throws Exception {
        if (mode().equals("shutdown-failure")) throw new IllegalStateException("Fixture shutdown failure");
        if (!mode().equals("thread-leak")) {
            running = false;
            if (worker != null) { worker.interrupt(); worker.join(1000); }
        }
        server.getChannelRegistrar().unregister(channel);
        if (socket != null) socket.close();
        if (file != null) file.close();
        buffer = null;
        return EventTask.withContinuation(continuation -> CompletableFuture.runAsync(continuation::resume));
    }
    public static final class ExtraListener {
        @Subscribe public void custom(CustomEvent event) { event.count.incrementAndGet(); }
    }
    public static final class CustomEvent { final AtomicLong count = new AtomicLong(); }
}
