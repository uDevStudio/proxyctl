package fixture;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;

public final class DeadlineVelocity {
    @Subscribe public void shutdown(ProxyShutdownEvent event) {
        long end = System.nanoTime() + 65_000_000_000L;
        while (System.nanoTime() < end) {
            try { Thread.sleep(100); } catch (InterruptedException ignored) { }
        }
    }
}
