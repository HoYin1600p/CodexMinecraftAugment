package com.hoyin1600p.cma.vault;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Holds one integrated-server vault clock paused. A plain {@code set(PAUSED)} does not stick: the vault's own listener
 * tick removes it once a player is more than 15 blocks from the start, so the hold re-asserts {@code PAUSED} at the end
 * of every server tick. The hold releases itself when the vault is gone or finished, or when the server stops.
 * All state changes happen on the server thread.
 */
public final class VaultClockHold {
    private static final Logger LOGGER = LogManager.getLogger("cma/vault");
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static volatile UUID held;
    private static volatile boolean pausedBeforeHold;

    private VaultClockHold() {
    }

    /** The held vault ID, or {@code null}. */
    public static UUID heldVault() {
        return held;
    }

    /** Server thread: start holding this vault's clock and pause it now. Returns whether it was already paused. */
    static boolean hold(VaultAdapter adapter, Object vault, UUID vaultId) {
        register();
        Object clock = requireClock(adapter, vault);
        boolean alreadyHeld = vaultId.equals(held);
        boolean wasPaused = adapter.has(clock, adapter.core().paused);
        if (!alreadyHeld) {
            pausedBeforeHold = wasPaused;
        }
        held = vaultId;
        if (!wasPaused) {
            adapter.flag(clock, adapter.core().paused);
        }
        return wasPaused;
    }

    /**
     * Server thread: stop holding. PAUSED is removed unless the clock was already paused when the hold began (for
     * example the pre-start pause in the start room), which is left for the vault's own logic to release.
     * Returns whether PAUSED was removed.
     */
    static boolean release(VaultAdapter adapter, Object vault) {
        held = null;
        Object clock = requireClock(adapter, vault);
        if (!pausedBeforeHold && adapter.has(clock, adapter.core().paused)) {
            adapter.remove(clock, adapter.core().paused);
            return true;
        }
        return false;
    }

    static boolean pausedBeforeHold() {
        return pausedBeforeHold;
    }

    private static Object requireClock(VaultAdapter adapter, Object vault) {
        Object clock = adapter.value(vault, adapter.core().clockKey);
        if (clock == null) {
            throw new IllegalStateException("vault has no clock");
        }
        return clock;
    }

    private static void register() {
        if (REGISTERED.compareAndSet(false, true)) {
            MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, TickEvent.ServerTickEvent.class,
                    VaultClockHold::onServerTick);
            MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class,
                    event -> held = null);
        }
    }

    private static void onServerTick(TickEvent.ServerTickEvent event) {
        UUID vaultId = held;
        if (event.phase != TickEvent.Phase.END || vaultId == null) {
            return;
        }
        VaultAdapter adapter = VaultAdapter.get();
        try {
            Optional<Object> vault = VaultServerOps.findVault(adapter, vaultId);
            if (vault.isEmpty() || adapter.has(vault.get(), adapter.core().finishedKey)) {
                held = null;
                LOGGER.info("Released the CMA vault clock hold: vault {} is gone or finished", vaultId);
                return;
            }
            Object clock = adapter.value(vault.get(), adapter.core().clockKey);
            if (clock != null && !adapter.has(clock, adapter.core().paused)) {
                adapter.flag(clock, adapter.core().paused);
            }
        } catch (RuntimeException exception) {
            held = null;
            LOGGER.warn("Released the CMA vault clock hold after an error", exception);
        }
    }
}
