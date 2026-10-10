package com.hoyin1600p.cma.edition.input;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Bounded keyboard-handler trace with loader-independent phases. */
public final class InputTrace {
    private static final Deque<KeyRecord> EVENTS = new ArrayDeque<>();
    private static boolean enabled;

    private InputTrace() { }

    public static void setEnabled(boolean value) { enabled = value; }
    public static boolean enabled() { return enabled; }

    public static void record(KeyEvent event, int action, String phase) {
        if (!enabled) return;
        EVENTS.addLast(new KeyRecord(Instant.now().toString(), event.key(), event.scancode(), action,
                event.modifiers(), phase, false, bindings(event)));
        while (EVENTS.size() > 512) EVENTS.removeFirst();
    }

    public static List<KeyRecord> recent(int limit) {
        return EVENTS.stream().skip(Math.max(0, EVENTS.size() - limit)).toList();
    }

    public static List<String> bindings(KeyEvent event) {
        List<String> matches = new ArrayList<>();
        for (KeyMapping mapping : Minecraft.getInstance().options.keyMappings) {
            if (mapping.matches(event)) matches.add(mapping.getName());
        }
        return List.copyOf(matches);
    }

    public static Map<String, List<String>> conflicts() {
        Map<String, List<String>> grouped = new TreeMap<>();
        for (KeyMapping mapping : Minecraft.getInstance().options.keyMappings) {
            if (!mapping.isUnbound()) {
                grouped.computeIfAbsent(mapping.getTranslatedKeyMessage().getString(), ignored -> new ArrayList<>())
                        .add(mapping.getName());
            }
        }
        grouped.entrySet().removeIf(entry -> entry.getValue().size() < 2);
        return grouped;
    }

    public static List<Map<String, Object>> catalog() {
        if (InputTrace.class.getClassLoader().getResource("net/neoforged/neoforge/client/settings/KeyModifier.class") != null) {
            throw new IllegalStateException("input.catalog requires a NeoForge key-modifier and conflict-context adapter; "
                    + "the loader-neutral KeyMapping API cannot report those fields accurately");
        }
        Map<String, List<String>> conflicts = conflicts();
        List<Map<String, Object>> result = new ArrayList<>();
        for (KeyMapping mapping : Minecraft.getInstance().options.keyMappings) {
            InputConstants.Key key = InputConstants.getKey(mapping.saveString());
            String display = mapping.getTranslatedKeyMessage().getString();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("translationKey", mapping.getName());
            item.put("category", mapping.getCategory().id().toString());
            item.put("bound", !mapping.isUnbound());
            item.put("displayKey", display);
            item.put("keyName", key.getName());
            item.put("keyType", key.getType().name().toLowerCase(Locale.ROOT));
            item.put("keyCode", key.getValue());
            item.put("modifier", "none");
            item.put("conflictContext", "vanilla");
            item.put("default", mapping.isDefault());
            item.put("down", mapping.isDown());
            item.put("conflicts", conflicts.getOrDefault(display, List.of()));
            result.add(item);
        }
        result.sort(Comparator.comparing(value -> String.valueOf(value.get("translationKey"))));
        return List.copyOf(result);
    }

    public record KeyRecord(String capturedAt, int key, int scanCode, int action, int modifiers,
                            String phase, boolean cancelled, List<String> matchingBindings) { }
}
