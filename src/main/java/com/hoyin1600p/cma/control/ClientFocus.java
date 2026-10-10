package com.hoyin1600p.cma.control;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Applies {@link PauseOnLostFocusPolicy} to Minecraft's options every client tick. */
public final class ClientFocus {
    private static final Logger LOGGER = LogManager.getLogger("cma/focus");

    private ClientFocus() { }

    public static void tick(Minecraft minecraft) {
        if (minecraft.options != null && PauseOnLostFocusPolicy.enforce(new OptionsPauseSetting(minecraft.options))) {
            LOGGER.info("CMA turned off Pause on Lost Focus so the client keeps running without window focus");
        }
    }

    private record OptionsPauseSetting(Options options) implements PauseOnLostFocusPolicy.Setting {
        @Override
        public boolean enabled() {
            return options.pauseOnLostFocus;
        }

        @Override
        public void disable() {
            options.pauseOnLostFocus = false;
        }

        @Override
        public void save() {
            options.save();
        }
    }
}
