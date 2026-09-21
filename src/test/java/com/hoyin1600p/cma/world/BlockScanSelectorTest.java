package com.hoyin1600p.cma.world;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BlockScanSelectorTest {
    @Test void namespaceSelectorMatchesOnlyExactNamespace() {
        var selector = BlockScanSelector.parse("ae2:*");
        assertEquals(BlockScanSelector.Kind.NAMESPACE, selector.kind());
        assertTrue(selector.matchesId(ResourceLocation.parse("ae2:crafting_terminal")));
        assertFalse(selector.matchesId(ResourceLocation.parse("ae2things:disk")));
        assertFalse(selector.matchesId(ResourceLocation.parse("minecraft:iron_block")));
        assertFalse(selector.matchesId(null));
    }
    @Test void preservesExactDefaultNamespaceTagsAndNonAir() {
        assertTrue(BlockScanSelector.parse("stone").matchesId(ResourceLocation.parse("minecraft:stone")));
        assertEquals(BlockScanSelector.Kind.TAG, BlockScanSelector.parse("#forge:ores/iron").kind());
        for (String value : new String[]{null, "", " ", "*"}) {
            assertEquals(BlockScanSelector.Kind.NON_AIR, BlockScanSelector.parse(value).kind());
        }
    }
    @Test void rejectsMalformedSelectorsAsArgumentErrors() {
        for (String value : new String[]{"ae2:term*", "*:terminal", "AE2:*", ":*", "#ae2:*", "#", "ae2:", "ae2:a:b", "a b", "x".repeat(257)}) {
            assertThrows(IllegalArgumentException.class, () -> BlockScanSelector.parse(value), value);
        }
    }
}
