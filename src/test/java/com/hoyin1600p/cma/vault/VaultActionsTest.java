package com.hoyin1600p.cma.vault;

import com.hoyin1600p.cma.api.ActionOutcome;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VaultActionsTest {
    @Test
    void writesFailClearlyWithoutAnIntegratedServer() throws Exception {
        ActionOutcome outcome = VaultActions.serverAction("vault.time.add", "test", () -> null,
                VaultActions.NO_INTEGRATED_SERVER, null).start(null).tick(null);
        assertFalse(outcome.success());
        assertEquals("vault writes require a singleplayer world; server-side testing is not supported yet",
                outcome.message());
    }

    @Test
    void adapterReportsUnavailableWithAReasonWhenClassesAreMissing() {
        VaultAdapter missing = new VaultAdapter("com.example.missing", "com.example.missing.ispawner", () -> true,
                VaultActionsTest.class.getClassLoader());
        assertFalse(missing.available());
        assertTrue(missing.unavailableReason().contains("com.example.missing.core.data.key.GenericFieldKey"),
                missing.unavailableReason());
        assertEquals(List.of(), missing.capabilities());
        assertThrows(VaultAdapter.VaultUnavailableException.class, missing::core);

        VaultAdapter notInstalled = new VaultAdapter(VaultAdapter.VAULT_PACKAGE, VaultAdapter.ISPAWNER_PACKAGE,
                () -> false, VaultActionsTest.class.getClassLoader());
        assertFalse(notInstalled.available());
        assertEquals("the_vault is not installed", notInstalled.unavailableReason());
    }

    @Test
    void validatesTimeArgumentsBeforeQueueing() {
        assertThrows(IllegalArgumentException.class, () -> VaultActions.timeAdd(0));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.timeAdd(86_401));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.timeAdd(-86_401));
        assertEquals("vault.time.add", VaultActions.timeAdd(-30).type());
        assertThrows(IllegalArgumentException.class, () -> VaultActions.timeSet(-1));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.timeSet(86_401));
        assertEquals("vault.time.set", VaultActions.timeSet(0).type());
    }

    @Test
    void validatesTeleportTargetCombinations() {
        assertEquals("cake", VaultActions.teleportTarget("CAKE", null, null, null, null, null).kind());
        assertEquals("start", VaultActions.teleportTarget("start", null, null, null, null, null).kind());
        assertEquals("pos", VaultActions.teleportTarget("pos", 1.0, 64.0, -3.5, null, null).kind());
        assertEquals("region", VaultActions.teleportTarget("region", null, null, null, -1, 2).kind());
        assertThrows(IllegalArgumentException.class,
                () -> VaultActions.teleportTarget("cake", 1.0, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> VaultActions.teleportTarget("start", null, null, null, 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> VaultActions.teleportTarget("pos", 1.0, 64.0, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> VaultActions.teleportTarget("pos", 1.0, 64.0, 2.0, 0, null));
        assertThrows(IllegalArgumentException.class,
                () -> VaultActions.teleportTarget("pos", Double.NaN, 64.0, 2.0, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> VaultActions.teleportTarget("region", null, null, null, 1, null));
        assertThrows(IllegalArgumentException.class,
                () -> VaultActions.teleportTarget("region", 1.0, null, null, 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> VaultActions.teleportTarget("spawn", null, null, null, null, null));
    }

    @Test
    void validatesScanAndModifierArguments() {
        assertThrows(IllegalArgumentException.class, () -> VaultActions.roomScan(1, null, 0, 10, ""));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.roomScan(null, null, 3, 10, ""));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.roomScan(null, null, 0, 0, ""));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.roomScan(null, null, 0, 10, "chests,ores"));
        assertEquals("vault.room.scan", VaultActions.roomScan(-2, 3, 2, 512, "cakes").type());

        assertThrows(IllegalArgumentException.class, () -> VaultActions.modifierAdd("Not A Valid Id", 1, true));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.modifierAdd("the_vault:speed", 0, true));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.modifierAdd("the_vault:speed", 101, true));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.modifierRemove("the_vault:speed", 0));
        assertEquals("vault.modifier.remove", VaultActions.modifierRemove("the_vault:speed", null).type());
        assertThrows(IllegalArgumentException.class, () -> VaultActions.modifiersAvailable("", 0, 0));
        assertThrows(IllegalArgumentException.class, () -> VaultActions.templateCache(257));
    }
}
