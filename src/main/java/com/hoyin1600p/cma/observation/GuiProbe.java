package com.hoyin1600p.cma.observation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Response shapes and argument rules for the GUI test probes {@code inventory.tooltip}, {@code screen.creative_tab}
 * and {@code world.inspect.block}. Minecraft-independent so the Forge 1.18.2 root and every edition compile this
 * one source and answer with identical JSON; do not add game types. Each edition supplies only the game reads.
 */
public final class GuiProbe {
    /** Largest number of creative-tab items returned in one response. */
    public static final int MAX_TAB_ITEMS = 4096;

    private static final Set<String> VANILLA_LEGACY_TABS = Set.of(
            "buildingblocks", "decorations", "redstone", "transportation", "misc", "search", "food", "tools",
            "combat", "brewing", "materials", "inventory", "hotbar");

    private static final char SECTION = (char) 0xA7;

    private GuiProbe() {
    }

    /** Where {@code inventory.tooltip} reads its stack from. */
    public enum Source { SLOT, MENU_SLOT, HELD, ITEM }

    /** Validated {@code inventory.tooltip} arguments; {@code index} is used by SLOT and MENU_SLOT, {@code item} by ITEM. */
    public record TooltipRequest(Source source, int index, String item, boolean advanced) {
        public String describe() {
            return switch (source) {
                case SLOT -> "slot " + index;
                case MENU_SLOT -> "menu slot " + index;
                case HELD -> "held item";
                case ITEM -> item;
            };
        }
    }

    /** An item id and the optional trailing {@code {nbt}} or {@code [components]} text. */
    public record ItemSpec(String id, String data) {
    }

    /** Requires exactly one of the four sources. {@code held} counts only when true. */
    public static TooltipRequest tooltipRequest(Integer slot, Integer menuSlot, Boolean held, String item, boolean advanced) {
        boolean useHeld = Boolean.TRUE.equals(held);
        boolean useItem = item != null && !item.isBlank();
        int given = (slot != null ? 1 : 0) + (menuSlot != null ? 1 : 0) + (useHeld ? 1 : 0) + (useItem ? 1 : 0);
        if (given != 1) {
            throw new IllegalArgumentException("Give exactly one of slot, menuSlot, held=true or item");
        }
        if (slot != null) {
            if (slot < 0 || slot > 40) {
                throw new IllegalArgumentException("slot must be between 0 and 40 (0-8 hotbar, 36-39 armor, 40 offhand)");
            }
            return new TooltipRequest(Source.SLOT, slot, null, advanced);
        }
        if (menuSlot != null) {
            if (menuSlot < 0) {
                throw new IllegalArgumentException("menuSlot must be at least 0");
            }
            return new TooltipRequest(Source.MENU_SLOT, menuSlot, null, advanced);
        }
        if (useHeld) {
            return new TooltipRequest(Source.HELD, 0, null, advanced);
        }
        return new TooltipRequest(Source.ITEM, 0, item.trim(), advanced);
    }

    /** Splits {@code namespace:id{...}} or {@code namespace:id[...]} into the id and the bracketed remainder. */
    public static ItemSpec parseItem(String text) {
        String trimmed = text == null ? "" : text.trim();
        int cut = trimmed.length();
        for (int index = 0; index < trimmed.length(); index++) {
            char c = trimmed.charAt(index);
            if (c == '{' || c == '[') {
                cut = index;
                break;
            }
        }
        String id = trimmed.substring(0, cut).trim();
        if (id.isEmpty()) {
            throw new IllegalArgumentException("item needs an item id");
        }
        String data = trimmed.substring(cut);
        if (!data.isEmpty()) {
            char open = data.charAt(0);
            char close = open == '{' ? '}' : ']';
            if (data.charAt(data.length() - 1) != close) {
                throw new IllegalArgumentException("item data must end with '" + close + "'");
            }
        }
        return new ItemSpec(id, data);
    }

    /** Removes legacy {@code section sign + code} formatting pairs. */
    public static String plain(String text) {
        if (text == null || text.indexOf(SECTION) < 0) {
            return text == null ? "" : text;
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); index++) {
            char c = text.charAt(index);
            if (c == SECTION) {
                index++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    public static Map<String, Object> tooltipData(TooltipRequest request, String itemId, int count,
                                                  List<String> lines, List<String> linesRaw) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("item", itemId);
        data.put("count", count);
        data.put("source", request.describe());
        data.put("advanced", request.advanced());
        List<String> plainLines = new ArrayList<>(lines.size());
        for (String line : lines) {
            plainLines.add(plain(line));
        }
        data.put("lines", plainLines);
        data.put("linesRaw", linesRaw);
        return data;
    }

    /** Result of {@code world.inspect.block}; {@code blockEntity} is the SNBT text and omitted when there is none. */
    public static Map<String, Object> blockData(int x, int y, int z, boolean loaded, String id,
                                                Map<String, String> properties, String blockEntityType,
                                                String blockEntitySnbt) {
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> pos = new LinkedHashMap<>();
        pos.put("x", x);
        pos.put("y", y);
        pos.put("z", z);
        data.put("pos", pos);
        data.put("loaded", loaded);
        if (!loaded) {
            return data;
        }
        data.put("id", id);
        data.put("properties", new TreeMap<>(properties));
        if (blockEntitySnbt != null) {
            data.put("blockEntityType", blockEntityType);
            data.put("blockEntity", blockEntitySnbt);
        }
        return data;
    }

    /** One creative-tab entry: registry id, plain name and stack size. */
    public record TabItem(String id, String name, int count) {
    }

    public static Map<String, Object> creativeTabData(String tab, String title, int page, List<TabItem> items, int limit) {
        int cap = Math.max(1, Math.min(limit, MAX_TAB_ITEMS));
        List<Map<String, Object>> listed = new ArrayList<>();
        for (TabItem item : items) {
            if (listed.size() >= cap) {
                break;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", item.id());
            entry.put("name", plain(item.name()));
            entry.put("count", item.count());
            listed.add(entry);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tab", tab);
        data.put("title", plain(title));
        data.put("page", page);
        data.put("itemCount", items.size());
        data.put("truncated", items.size() > listed.size());
        data.put("items", listed);
        return data;
    }

    /**
     * 1.18.2 creative tabs have no registry id. A request {@code namespace:path} matches a tab's language key
     * ({@code CreativeModeTab.getRecipeFolderName()}) ignoring case and underscores. The {@code minecraft} namespace
     * selects vanilla tabs only; any other namespace selects a modded tab with that key.
     */
    public static boolean legacyTabMatches(String requested, String langKey) {
        if (requested == null || langKey == null) {
            return false;
        }
        int colon = requested.indexOf(':');
        String namespace = colon < 0 ? "minecraft" : requested.substring(0, colon).toLowerCase(Locale.ROOT);
        String path = colon < 0 ? requested : requested.substring(colon + 1);
        String wanted = normalizeTab(path);
        String actual = normalizeTab(langKey);
        boolean vanilla = VANILLA_LEGACY_TABS.contains(actual);
        if (namespace.equals("minecraft")) {
            return vanilla && wanted.equals(actual);
        }
        // Modded 1.18.2 tabs usually use the mod id as their key, so examplemod:examplemod_tab matches key "examplemod".
        boolean sameKey = wanted.equals(actual)
                || (wanted.endsWith("tab") && wanted.substring(0, wanted.length() - 3).equals(actual));
        return !vanilla && sameKey;
    }

    private static String normalizeTab(String text) {
        return text.replace("_", "").toLowerCase(Locale.ROOT);
    }

    /** Largest accepted GLFW modifier mask (Shift 1, Control 2, Alt 4, Super 8). */
    public static final int MAX_MODIFIERS = 15;

    /** Validates the optional {@code modifiers} argument of {@code inventory.tooltip}; absent means none. */
    public static int tooltipModifiers(Integer modifiers) {
        int mask = modifiers == null ? 0 : modifiers;
        if (mask < 0 || mask > MAX_MODIFIERS) {
            throw new IllegalArgumentException("modifiers must be a GLFW modifier mask between 0 and " + MAX_MODIFIERS
                    + " (Shift 1, Control 2, Alt 4, Super 8)");
        }
        return mask;
    }

    /** Same as {@link #tooltipData} plus the modifier mask the lines were read with. */
    public static Map<String, Object> tooltipData(TooltipRequest request, String itemId, int count,
                                                  List<String> lines, List<String> linesRaw, int modifiers) {
        Map<String, Object> data = tooltipData(request, itemId, count, lines, linesRaw);
        data.put("modifiers", modifiers);
        return data;
    }

    /**
     * Result of {@code world.pick_block}. {@code hitType} is the crosshair target the pick used (block, entity or
     * miss); {@code nbt} is the picked stack's tag as SNBT and empty when the stack has none.
     */
    public static Map<String, Object> pickData(String hitType, String targetId, boolean sneak, boolean control,
                                               String item, int count, String nbt, int selectedSlot) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("hitType", hitType);
        if (targetId != null) {
            data.put("target", targetId);
        }
        data.put("sneak", sneak);
        data.put("control", control);
        data.put("item", item);
        data.put("count", count);
        data.put("hasNbt", nbt != null && !nbt.isEmpty());
        data.put("nbt", nbt == null ? "" : nbt);
        data.put("selectedSlot", selectedSlot);
        return data;
    }

    /** Lower-case name of a vanilla hit-result type: {@code block}, {@code entity} or {@code miss}. */
    public static String hitTypeName(String vanillaName) {
        return vanillaName == null ? "miss" : vanillaName.toLowerCase(Locale.ROOT);
    }

    /**
     * Result of {@code world.inspect.ticks}. The scheduled-tick flags answer "is a tick of this block or fluid
     * queued at this exact position"; the counts are the whole level's pending queues.
     */
    public static Map<String, Object> tickData(int x, int y, int z, String block, String fluid,
                                               boolean blockTickScheduled, boolean fluidTickScheduled,
                                               int blockTickCount, int fluidTickCount) {
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> pos = new LinkedHashMap<>();
        pos.put("x", x);
        pos.put("y", y);
        pos.put("z", z);
        data.put("pos", pos);
        data.put("block", block);
        data.put("fluid", fluid);
        data.put("blockTickScheduled", blockTickScheduled);
        data.put("fluidTickScheduled", fluidTickScheduled);
        data.put("pendingCount", blockTickCount + fluidTickCount);
        data.put("blockTickCount", blockTickCount);
        data.put("fluidTickCount", fluidTickCount);
        return data;
    }

    /** Failure text for {@code world.inspect.ticks} when only a remote server is attached. */
    public static final String NO_INTEGRATED_SERVER = "no_integrated_server: scheduled ticks can only be read from the "
            + "integrated server of a singleplayer world";
}
