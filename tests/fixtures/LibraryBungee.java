package fixture;

import java.nio.file.*;
import net.md_5.bungee.api.plugin.Plugin;
import org.apache.commons.lang3.StringUtils;

public final class LibraryBungee extends Plugin {
    @Override public void onEnable() {
        try {
            Files.createDirectories(getDataFolder().toPath());
            Files.writeString(getDataFolder().toPath().resolve("library.txt"), StringUtils.reverse("verified"));
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }
}
