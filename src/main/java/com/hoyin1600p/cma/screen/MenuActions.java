package com.hoyin1600p.cma.screen;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraftforge.client.ConfigGuiHandler;
import net.minecraftforge.client.gui.ModListScreen;
import net.minecraftforge.fml.ModList;

import java.util.Map;
import java.util.function.Function;

/** Semantic menu entry, independent of native keyboard focus and screen key dispatch. */
public final class MenuActions {
    private MenuActions() { }

    public static ControlAction pauseMenu() { return action(null, context -> new MinecraftMenus(context.minecraft())); }

    public static ControlAction modConfig(String modId) {
        if (modId == null || !modId.matches("[a-z][a-z0-9_]{1,63}")) {
            throw new IllegalArgumentException("modId must be an exact Forge mod ID (2-64 lowercase letters, digits or underscores)");
        }
        return action(modId, context -> new MinecraftMenus(context.minecraft()));
    }

    static ControlAction action(String modId, Function<ControlContext, Backend> backendFactory) {
        return new ControlAction() {
            public String type() { return modId == null ? "screen_open_pause_menu" : "screen_open_mod_config"; }
            public String describe() { return modId == null ? "Open and verify the vanilla pause menu" : "Open and verify registered Forge configuration for " + modId; }
            public ActionExecution start(ControlContext context) {
                return new Transition(backendFactory.apply(context), modId);
            }
        };
    }

    interface Backend {
        Object current();
        String name(Object screen);
        boolean worldLoaded();
        boolean pauseScreen(Object screen);
        boolean configParent(Object screen);
        boolean modLoaded(String id);
        boolean configAvailable(String id);
        Object createConfig(String id, Object parent);
        void pause();
        void display(Object screen);
    }

    private static final class Transition implements ActionExecution {
        private final Backend backend;
        private final String modId;
        private Object before;
        private Object expected;
        private boolean requested;
        private int ticks;

        Transition(Backend backend, String modId) { this.backend = backend; this.modId = modId; }

        public ActionOutcome tick(ControlContext context) {
            if (++ticks > 20) return failure("timeout", "Timed out verifying the requested screen");
            if (requested) {
                if (backend.current() != expected) return failure("screen_replaced", "Requested screen was cancelled or replaced by another screen");
                if (modId == null && !backend.worldLoaded()) return failure("world_unloaded", "World unloaded while opening pause menu");
                return success(false);
            }
            before = backend.current();
            if (modId == null) {
                if (!backend.worldLoaded()) return failure("no_world", "Pause menu requires a loaded client world");
                if (backend.pauseScreen(before)) { expected = before; return success(true); }
                if (before != null) return failure("screen_already_open", "Close the current screen before opening the pause menu");
                backend.pause();
                expected = backend.current();
                if (!backend.pauseScreen(expected)) return failure("pause_not_opened", "Minecraft did not open a vanilla pause menu");
            } else {
                if (!backend.modLoaded(modId)) return failure("mod_not_loaded", "Mod is not loaded: " + modId);
                if (!backend.configAvailable(modId)) return failure("config_unavailable", "Mod has no registered Forge configuration screen: " + modId);
                if (!backend.configParent(before)) return failure("unsafe_parent", "Open the pause menu, title screen or Forge Mods screen first; existing custom screens are not discarded");
                expected = backend.createConfig(modId, before);
                if (expected == null || expected == before) return failure("invalid_factory_result", "Mod configuration factory returned no new screen");
                requested = true;
                backend.display(expected);
            }
            requested = true;
            return null; // Verify again on the next client tick, not merely after dispatch.
        }

        public void cancel(ControlContext context) {
            if (requested && expected != null && backend.current() == expected) backend.display(before);
        }

        private ActionOutcome success(boolean alreadyOpen) {
            return new ActionOutcome(true, "Verified requested screen", Map.of(
                    "verified", true, "alreadyOpen", alreadyOpen, "screenClass", backend.name(expected),
                    "previousScreen", backend.name(before), "modId", modId == null ? "" : modId, "elapsedTicks", ticks));
        }

        private ActionOutcome failure(String reason, String message) {
            return new ActionOutcome(false, message, Map.of("verified", false, "reason", reason,
                    "screenClass", backend.name(backend.current()), "modId", modId == null ? "" : modId));
        }
    }

    private record MinecraftMenus(Minecraft minecraft) implements Backend {
        public Object current() { return minecraft.screen; }
        public String name(Object screen) { return screen == null ? "none" : screen.getClass().getName(); }
        public boolean worldLoaded() { return minecraft.player != null && minecraft.level != null; }
        public boolean pauseScreen(Object screen) { return screen instanceof PauseScreen; }
        public boolean configParent(Object screen) { return screen instanceof PauseScreen || screen instanceof TitleScreen || screen instanceof ModListScreen; }
        public boolean modLoaded(String id) { return ModList.get().isLoaded(id); }
        public boolean configAvailable(String id) {
            return ModList.get().getModContainerById(id).flatMap(container -> ConfigGuiHandler.getGuiFactoryFor(container.getModInfo())).isPresent();
        }
        public Object createConfig(String id, Object parent) {
            Screen mods = parent instanceof ModListScreen ? (Screen) parent : new ModListScreen((Screen) parent);
            return ModList.get().getModContainerById(id)
                    .flatMap(container -> ConfigGuiHandler.getGuiFactoryFor(container.getModInfo()))
                    .map(factory -> factory.apply(minecraft, mods)).orElse(null);
        }
        public void pause() { minecraft.pauseGame(false); }
        public void display(Object screen) { minecraft.setScreen((Screen) screen); }
    }
}
