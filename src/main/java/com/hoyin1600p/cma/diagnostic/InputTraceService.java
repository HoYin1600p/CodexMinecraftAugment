package com.hoyin1600p.cma.diagnostic;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class InputTraceService {
    private static final int MAX_EVENTS = 512;

    private final Deque<KeyEvent> events = new ArrayDeque<>();
    private volatile boolean enabled;

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public synchronized void clear() {
        events.clear();
    }

    public void record(int key, int scanCode, int action, int modifiers) {
        record(key, scanCode, action, modifiers, "forge", false);
    }

    public void record(int key, int scanCode, int action, int modifiers, String phase, boolean cancelled) {
        if (!enabled) {
            return;
        }
        List<String> matches = matchingBindings(Minecraft.getInstance(), key, scanCode);
        KeyEvent event = new KeyEvent(
                Instant.now().toString(), key, scanCode, action, modifiers, phase, cancelled, matches
        );
        synchronized (this) {
            events.addLast(event);
            while (events.size() > MAX_EVENTS) {
                events.removeFirst();
            }
        }
    }

    public synchronized List<KeyEvent> recent(int limit) {
        int bounded = Math.max(0, Math.min(limit, events.size()));
        List<KeyEvent> result = new ArrayList<>(bounded);
        int skip = events.size() - bounded;
        int index = 0;
        for (KeyEvent event : events) {
            if (index++ >= skip) {
                result.add(event);
            }
        }
        return Collections.unmodifiableList(result);
    }

    public Map<String, Object> bindingReport(int key, int scanCode) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("key", key);
        result.put("scanCode", scanCode);
        result.put("bindings", matchingBindings(Minecraft.getInstance(), key, scanCode));
        return result;
    }

    public Map<String, List<String>> conflicts() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) {
            return Collections.emptyMap();
        }
        Map<String, List<String>> grouped = new TreeMap<>();
        for (KeyMapping mapping : minecraft.options.keyMappings) {
            if (mapping.isUnbound()) {
                continue;
            }
            String key = mapping.getTranslatedKeyMessage().getString();
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(mapping.getName());
        }
        grouped.entrySet().removeIf(entry -> entry.getValue().size() < 2);
        return Collections.unmodifiableMap(grouped);
    }

    public List<Map<String, Object>> catalog() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) {
            return Collections.emptyList();
        }
        Map<String, List<String>> conflicts = conflicts();
        List<Map<String, Object>> result = new ArrayList<>();
        for (KeyMapping mapping : minecraft.options.keyMappings) {
            Map<String, Object> item = new LinkedHashMap<>();
            String displayKey = mapping.getTranslatedKeyMessage().getString();
            item.put("translationKey", mapping.getName());
            item.put("category", mapping.getCategory());
            item.put("bound", !mapping.isUnbound());
            item.put("displayKey", displayKey);
            item.put("keyName", mapping.getKey().getName());
            item.put("keyType", mapping.getKey().getType().name().toLowerCase(java.util.Locale.ROOT));
            item.put("keyCode", mapping.getKey().getValue());
            item.put("modifier", mapping.getKeyModifier().name().toLowerCase(java.util.Locale.ROOT));
            item.put("conflictContext", mapping.getKeyConflictContext().getClass().getName());
            item.put("default", mapping.isDefault());
            item.put("down", mapping.isDown());
            item.put("conflicts", conflicts.getOrDefault(displayKey, List.of()));
            result.add(Collections.unmodifiableMap(item));
        }
        result.sort(java.util.Comparator.comparing(value -> String.valueOf(value.get("translationKey"))));
        return Collections.unmodifiableList(result);
    }

    private static List<String> matchingBindings(Minecraft minecraft, int key, int scanCode) {
        if (minecraft == null || minecraft.options == null) {
            return Collections.emptyList();
        }
        List<String> matches = new ArrayList<>();
        for (KeyMapping mapping : minecraft.options.keyMappings) {
            if (mapping.matches(key, scanCode)) {
                matches.add(mapping.getName());
            }
        }
        return Collections.unmodifiableList(matches);
    }

    public record KeyEvent(
            String capturedAt,
            int key,
            int scanCode,
            int action,
            int modifiers,
            String phase,
            boolean cancelled,
            List<String> matchingBindings
    ) {
    }
}
