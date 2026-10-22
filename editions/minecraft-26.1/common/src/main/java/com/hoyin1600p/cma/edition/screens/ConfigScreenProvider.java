package com.hoyin1600p.cma.edition.screens;

import net.minecraft.client.gui.screens.Screen;

import java.util.Optional;
import java.util.ServiceLoader;

/** Loader-owned registered configuration factories, discovered without extending the platform API. */
public interface ConfigScreenProvider {
    String loader();
    Optional<Factory> factory(String modId);

    default boolean isConfigParent(Screen screen) { return false; }

    @FunctionalInterface
    interface Factory {
        Screen create(Screen parent);
    }

    static Optional<ConfigScreenProvider> find(String loader) {
        for (ConfigScreenProvider provider : ServiceLoader.load(ConfigScreenProvider.class, ConfigScreenProvider.class.getClassLoader())) {
            if (provider.loader().equals(loader)) return Optional.of(provider);
        }
        return Optional.empty();
    }
}
