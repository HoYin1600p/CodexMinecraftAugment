package com.hoyin1600p.cma.edition.screens;

import com.hoyin1600p.cma.api.ActionOutcome;

import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** Pure transition logic: retain the parent, request once, and verify on a later client tick. */
public final class ConfigScreenTransition<S> {
    public interface Backend<S> {
        S current();
        String name(S screen);
        boolean modLoaded(String id);
        Optional<Function<S, S>> factory(String id);
        boolean safeParent(S screen);
        String unavailableMessage(String id);
        void display(S screen);
    }

    private final Backend<S> backend;
    private final String modId;
    private S before, expected;
    private boolean requested;
    private int ticks;

    public ConfigScreenTransition(Backend<S> backend, String modId) {
        requireModId(modId);
        this.backend = backend;
        this.modId = modId;
    }

    public static void requireModId(String id) {
        if (id == null || !id.matches("[a-z][a-z0-9_]{1,63}")) {
            throw new IllegalArgumentException("modId must be an exact mod ID (2-64 lowercase letters, digits or underscores)");
        }
    }

    public ActionOutcome tick() {
        if (++ticks > 20) return failure("timeout", "Timed out verifying the requested screen");
        if (requested) {
            if (backend.current() != expected) return failure("screen_replaced", "Requested screen was cancelled or replaced by another screen");
            return ActionOutcome.success("Verified requested screen", Map.of("verified", true, "alreadyOpen", false,
                    "screenClass", backend.name(expected), "previousScreen", backend.name(before), "modId", modId, "elapsedTicks", ticks));
        }
        before = backend.current();
        if (!backend.modLoaded(modId)) return failure("mod_not_loaded", "Mod is not loaded: " + modId);
        Optional<Function<S, S>> factory = backend.factory(modId);
        if (factory.isEmpty()) return failure("config_unavailable", backend.unavailableMessage(modId));
        if (!backend.safeParent(before)) return failure("unsafe_parent", "Open the pause menu, title screen or loader Mods screen first; existing custom screens are not discarded");
        expected = factory.get().apply(before);
        if (expected == null || expected == before) return failure("invalid_factory_result", "Mod configuration factory returned no new screen");
        requested = true;
        backend.display(expected);
        return null;
    }

    public void cancel() {
        if (requested && expected != null && backend.current() == expected) backend.display(before);
    }

    private ActionOutcome failure(String reason, String message) {
        return new ActionOutcome(false, message, Map.of("verified", false, "reason", reason,
                "screenClass", backend.name(backend.current()), "modId", modId));
    }
}
