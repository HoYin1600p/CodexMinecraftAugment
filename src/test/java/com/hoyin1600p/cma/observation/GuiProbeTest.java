package com.hoyin1600p.cma.observation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiProbeTest {
    private static final String S = String.valueOf((char) 0xA7);


    @Test
    void tooltipNeedsExactlyOneSource() {
        assertThrows(IllegalArgumentException.class, () -> GuiProbe.tooltipRequest(null, null, null, null, false));
        assertThrows(IllegalArgumentException.class, () -> GuiProbe.tooltipRequest(1, 2, null, null, false));
        assertThrows(IllegalArgumentException.class, () -> GuiProbe.tooltipRequest(1, null, true, null, false));
        assertThrows(IllegalArgumentException.class, () -> GuiProbe.tooltipRequest(null, null, false, " ", false));
        assertEquals(GuiProbe.Source.HELD, GuiProbe.tooltipRequest(null, null, true, null, false).source());
        assertEquals(GuiProbe.Source.SLOT, GuiProbe.tooltipRequest(3, null, false, null, true).source());
        assertEquals(GuiProbe.Source.MENU_SLOT, GuiProbe.tooltipRequest(null, 12, null, null, false).source());
        assertThrows(IllegalArgumentException.class, () -> GuiProbe.tooltipRequest(41, null, null, null, false));
    }

    @Test
    void itemTextSplitsIdFromData() {
        assertEquals("minecraft:stone", GuiProbe.parseItem("minecraft:stone").id());
        GuiProbe.ItemSpec nbt = GuiProbe.parseItem("minecraft:diamond_sword{display:{Lore:['\"x\"']}}");
        assertEquals("minecraft:diamond_sword", nbt.id());
        assertTrue(nbt.data().startsWith("{display"));
        assertEquals("[minecraft:custom_name='\"A\"']", GuiProbe.parseItem("minecraft:stick[minecraft:custom_name='\"A\"']").data());
        assertThrows(IllegalArgumentException.class, () -> GuiProbe.parseItem("minecraft:stick{broken"));
        assertThrows(IllegalArgumentException.class, () -> GuiProbe.parseItem("{}"));
    }

    @Test
    void plainTextDropsFormattingCodes() {
        assertEquals("Test lore", GuiProbe.plain(S + "5" + S + "oTest lore"));
        assertEquals("", GuiProbe.plain(null));
    }

    @Test
    void tooltipDataKeepsRawLines() {
        GuiProbe.TooltipRequest request = GuiProbe.tooltipRequest(null, null, true, null, false);
        Map<String, Object> data = GuiProbe.tooltipData(request, "minecraft:stick", 1,
                List.of("Stick", S + "oLore"), List.of("{\"text\":\"Stick\"}", "{\"text\":\"Lore\"}"));
        assertEquals(List.of("Stick", "Lore"), data.get("lines"));
        assertEquals(2, ((List<?>) data.get("linesRaw")).size());
        assertEquals("held item", data.get("source"));
    }

    @Test
    void blockDataOmitsBlockEntityWhenAbsent() {
        Map<String, Object> plain = GuiProbe.blockData(1, 2, 3, true, "minecraft:oak_stairs",
                Map.of("facing", "east", "half", "bottom"), null, null);
        assertEquals("minecraft:oak_stairs", plain.get("id"));
        assertFalse(plain.containsKey("blockEntity"));
        Map<String, Object> chest = GuiProbe.blockData(1, 2, 3, true, "minecraft:chest", Map.of(),
                "minecraft:chest", "{id:\"minecraft:chest\"}");
        assertEquals("{id:\"minecraft:chest\"}", chest.get("blockEntity"));
        assertFalse(GuiProbe.blockData(1, 2, 3, false, null, Map.of(), null, null).containsKey("id"));
    }

    @Test
    void creativeTabDataLimitsItems() {
        Map<String, Object> data = GuiProbe.creativeTabData("minecraft:search", "Search", 0, List.of(
                new GuiProbe.TabItem("minecraft:stone", "Stone", 1), new GuiProbe.TabItem("minecraft:dirt", "Dirt", 1)), 1);
        assertEquals(2, data.get("itemCount"));
        assertEquals(true, data.get("truncated"));
        assertEquals(1, ((List<?>) data.get("items")).size());
    }

    @Test
    void tooltipModifiersAreAGlfwMask() {
        assertEquals(0, GuiProbe.tooltipModifiers(null));
        assertEquals(1, GuiProbe.tooltipModifiers(1));
        assertEquals(15, GuiProbe.tooltipModifiers(15));
        assertThrows(IllegalArgumentException.class, () -> GuiProbe.tooltipModifiers(16));
        assertThrows(IllegalArgumentException.class, () -> GuiProbe.tooltipModifiers(-1));
        GuiProbe.TooltipRequest request = GuiProbe.tooltipRequest(null, null, true, null, false);
        assertEquals(1, GuiProbe.tooltipData(request, "minecraft:stick", 1, List.of("a"), List.of("\"a\""), 1).get("modifiers"));
        assertFalse(GuiProbe.tooltipData(request, "minecraft:stick", 1, List.of("a"), List.of("\"a\"")).containsKey("modifiers"));
    }

    @Test
    void pickAndTickAnswersHaveStableShapes() {
        Map<String, Object> pick = GuiProbe.pickData(GuiProbe.hitTypeName("BLOCK"), "minecraft:chest", false, true,
                "minecraft:chest", 1, "{BlockEntityTag:{}}", 4);
        assertEquals("block", pick.get("hitType"));
        assertEquals(true, pick.get("hasNbt"));
        assertEquals(4, pick.get("selectedSlot"));
        Map<String, Object> plain = GuiProbe.pickData("miss", null, false, false, "minecraft:air", 0, null, 0);
        assertEquals("", plain.get("nbt"));
        assertEquals(false, plain.get("hasNbt"));
        assertFalse(plain.containsKey("target"));
        assertEquals("miss", GuiProbe.hitTypeName(null));

        Map<String, Object> ticks = GuiProbe.tickData(1, 2, 3, "minecraft:oak_leaves", "minecraft:water", false, true, 4, 5);
        assertEquals(false, ticks.get("blockTickScheduled"));
        assertEquals(true, ticks.get("fluidTickScheduled"));
        assertEquals(9, ticks.get("pendingCount"));
    }

    @Test
    void legacyTabNamesMatchVanillaAndModdedKeys() {
        assertTrue(GuiProbe.legacyTabMatches("minecraft:building_blocks", "buildingBlocks"));
        assertTrue(GuiProbe.legacyTabMatches("building_blocks", "buildingBlocks"));
        assertFalse(GuiProbe.legacyTabMatches("examplemod:building_blocks", "buildingBlocks"));
        assertTrue(GuiProbe.legacyTabMatches("examplemod:examplemod_tab", "examplemod_tab"));
        assertTrue(GuiProbe.legacyTabMatches("examplemod:examplemod_tab", "examplemod"));
        assertTrue(GuiProbe.legacyTabMatches("examplemod:examplemod", "examplemod"));
        assertFalse(GuiProbe.legacyTabMatches("examplemod:examplemod_tab", "food"));
        assertFalse(GuiProbe.legacyTabMatches("minecraft:examplemod_tab", "examplemod_tab"));
        assertFalse(GuiProbe.legacyTabMatches("minecraft:food", "tools"));
    }
}
