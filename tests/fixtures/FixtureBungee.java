package fixture;

import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.event.ProxyPingEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.event.EventHandler;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class FixtureBungee extends Plugin implements Listener {
    private final Properties config = new Properties();
    private final AtomicLong ticks = new AtomicLong();
    private final AtomicLong pings = new AtomicLong();
    private ScheduledExecutorService dedicated;
    private Thread worker;
    private volatile boolean running = true;
    private ServerSocket socket;
    private OutputStream file;
    private ByteBuffer buffer;
    public FixtureBungee() throws Exception {
        try (InputStream in = getResourceAsStream("fixture.properties")) { config.load(in); }
        if (mode().equals("constructor-failure")) throw new IllegalStateException("Fixture constructor failure");
    }
    private String mode() { return config.getProperty("mode", "normal"); }
    @Override public void onEnable() {
        try {
            Files.createDirectories(getDataFolder().toPath());
            file = Files.newOutputStream(getDataFolder().toPath().resolve("resource.bin"));
            buffer = ByteBuffer.allocateDirect(4096);
            socket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
            getProxy().registerChannel("fixture:test");
            getProxy().getPluginManager().registerListener(this, this);
            getProxy().getPluginManager().registerCommand(this, new Command("fixture", "", "fx") {
                @Override public void execute(CommandSender sender, String[] arguments) {
                    try {
                        String state = config.getProperty("version") + ":ticks=" + ticks.get() + ":pings=" + pings.get() + ":port=" + socket.getLocalPort();
                        Files.writeString(getDataFolder().toPath().resolve("state.txt"), state);
                        sender.sendMessage(new TextComponent(state));
                    } catch (IOException e) { throw new UncheckedIOException(e); }
                }
            });
            getProxy().getScheduler().schedule(this, () -> ticks.incrementAndGet(), 0, 10, TimeUnit.MILLISECONDS);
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
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    @EventHandler public void ping(ProxyPingEvent event) {
        pings.incrementAndGet();
        event.getResponse().setDescriptionComponent(new TextComponent("fixture-" + config.getProperty("version")));
    }
    @Override public void onDisable() {
        if (mode().equals("shutdown-failure")) throw new IllegalStateException("Fixture shutdown failure");
        if (!mode().equals("thread-leak")) {
            running = false;
            if (worker != null) { worker.interrupt(); try { worker.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
        }
        getProxy().unregisterChannel("fixture:test");
        try {
            if (socket != null) socket.close();
            if (file != null) file.close();
        } catch (IOException e) { throw new UncheckedIOException(e); }
        buffer = null;
    }
}
