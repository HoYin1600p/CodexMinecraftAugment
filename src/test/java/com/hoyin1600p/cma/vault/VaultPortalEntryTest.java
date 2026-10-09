package com.hoyin1600p.cma.vault;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VaultPortalEntryTest {
    @Test
    void serverCommandsFillTheFrameClearTheOpeningCentreThePlayerAndGiveACrystal() {
        VaultMath.PortalFrame frame = VaultMath.portalFrame(10, 64, -5, 180.0F);
        assertEquals(List.of(
                "/fill 9 63 -5 12 67 -5 the_vault:vault_stone",
                "/fill 10 64 -5 11 66 -5 minecraft:air",
                "/tp @s 10.5 64 -4.5",
                "/give @s the_vault:vault_crystal"), VaultPortalEntry.buildCommands(frame, true));
        assertEquals(3, VaultPortalEntry.buildCommands(frame, false).size());
    }

    @Test
    void recognisesVaultDimensionsOnly() {
        assertTrue(VaultPortalEntry.inVaultDimension(ResourceLocation.fromNamespaceAndPath("the_vault", "vault_ec59bb2f-1fa9-44d8-926d-b75f4f1207da")));
        assertFalse(VaultPortalEntry.inVaultDimension(ResourceLocation.fromNamespaceAndPath("minecraft", "overworld")));
        assertFalse(VaultPortalEntry.inVaultDimension(ResourceLocation.fromNamespaceAndPath("the_vault", "arena")));
    }

    @Test
    void boundsTheTimeout() {
        assertThrows(IllegalArgumentException.class, () -> VaultPortalEntry.enter(true, true, 59));
        assertThrows(IllegalArgumentException.class, () -> VaultPortalEntry.enter(true, true, 1201));
        assertEquals("vault.portal.enter", VaultPortalEntry.enter(false, false, 300).type());
    }
}
