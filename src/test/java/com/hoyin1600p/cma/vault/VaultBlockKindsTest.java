package com.hoyin1600p.cma.vault;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VaultBlockKindsTest {
    @Test
    void classifiesTheFixedVaultBlockIds() {
        assertEquals(VaultBlockKinds.Kind.CHESTS, VaultBlockKinds.classify("the_vault", "gilded_chest"));
        assertEquals(VaultBlockKinds.Kind.CHESTS, VaultBlockKinds.classify("the_vault", "wooden_chest_placeable"));
        assertEquals(VaultBlockKinds.Kind.CHESTS, VaultBlockKinds.classify("the_vault", "ornate_strongbox"));
        assertEquals(VaultBlockKinds.Kind.CHESTS, VaultBlockKinds.classify("the_vault", "living_barrel"));
        assertEquals(VaultBlockKinds.Kind.SPAWNERS, VaultBlockKinds.classify("ispawner", "spawner"));
        assertEquals(VaultBlockKinds.Kind.SPAWNERS, VaultBlockKinds.classify("the_vault", "elite_spawner"));
        assertEquals(VaultBlockKinds.Kind.DOORS, VaultBlockKinds.classify("the_vault", "vendor_door"));
        assertEquals(VaultBlockKinds.Kind.PYLONS, VaultBlockKinds.classify("the_vault", "pylon"));
        assertEquals(VaultBlockKinds.Kind.MONOLITHS, VaultBlockKinds.classify("the_vault", "monolith"));
        assertEquals(VaultBlockKinds.Kind.CAKES, VaultBlockKinds.classify("the_vault", "strawberry_cake"));
        assertEquals(VaultBlockKinds.Kind.CRATES, VaultBlockKinds.classify("the_vault", "vault_crate_cake"));
        assertEquals(VaultBlockKinds.Kind.COINS, VaultBlockKinds.classify("the_vault", "vault_gold"));
        assertNull(VaultBlockKinds.classify("minecraft", "chest"));
        assertNull(VaultBlockKinds.classify("the_vault", "barred_door"));
        assertNull(VaultBlockKinds.classify("the_vault", "cake_plaque"));
        assertNull(VaultBlockKinds.classify("ispawner", "controller"));
        assertTrue(VaultBlockKinds.isCake("the_vault", "cake"));
        assertFalse(VaultBlockKinds.isCake("minecraft", "cake"));
    }

    @Test
    void parsesKindListsStrictly() {
        assertEquals(EnumSet.allOf(VaultBlockKinds.Kind.class), VaultBlockKinds.parse(""));
        assertEquals(EnumSet.of(VaultBlockKinds.Kind.CHESTS, VaultBlockKinds.Kind.CAKES),
                VaultBlockKinds.parse(" Chests , cakes"));
        assertThrows(IllegalArgumentException.class, () -> VaultBlockKinds.parse("chests,ores"));
        assertThrows(IllegalArgumentException.class, () -> VaultBlockKinds.parse(" , "));
    }
}
