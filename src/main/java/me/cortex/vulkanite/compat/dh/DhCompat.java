package me.cortex.vulkanite.compat.dh;

import net.fabricmc.loader.api.FabricLoader;

/** Safe to load even when Distant Horizons isn't installed. */
public final class DhCompat {
    public static final boolean AVAILABLE = FabricLoader.getInstance().getModContainer("distanthorizons")
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString().equals("3.4.1")).orElse(false);
    public static volatile DhCapture capture;

    private DhCompat() {}
}
