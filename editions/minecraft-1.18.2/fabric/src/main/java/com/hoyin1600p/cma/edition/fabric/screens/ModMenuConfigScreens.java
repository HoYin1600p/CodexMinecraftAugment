package com.hoyin1600p.cma.edition.fabric.screens;

import com.hoyin1600p.cma.edition.screens.ConfigScreenProvider;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;

import java.util.Map;
import java.util.Optional;

/** Mod Menu's public API: a mod's own "modmenu" entrypoint, or a factory another mod provides for it. */
final class ModMenuConfigScreens {
    private ModMenuConfigScreens() {
    }

    static Optional<ConfigScreenProvider.Factory> factory(String modId) {
        ConfigScreenFactory<?> provided = null;
        for (EntrypointContainer<ModMenuApi> container
                : FabricLoader.getInstance().getEntrypointContainers("modmenu", ModMenuApi.class)) {
            ModMenuApi api = container.getEntrypoint();
            if (container.getProvider().getMetadata().getId().equals(modId)) {
                ConfigScreenFactory<?> own = api.getModConfigScreenFactory();
                if (own != null) {
                    return wrap(own);
                }
            }
            Map<String, ConfigScreenFactory<?>> others = api.getProvidedConfigScreenFactories();
            if (provided == null && others != null && others.get(modId) != null) {
                provided = others.get(modId);
            }
        }
        return provided == null ? Optional.empty() : wrap(provided);
    }

    private static Optional<ConfigScreenProvider.Factory> wrap(ConfigScreenFactory<?> factory) {
        return Optional.of(parent -> factory.create(parent));
    }
}
