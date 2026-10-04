package com.hoyin1600p.cma.edition.control;

import net.minecraft.client.KeyMapping;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tracks every key mapping CMA holds so cancellation, reset and logout can release all of them. */
public final class HeldKeys {
    private final Map<String, KeyMapping> held = new LinkedHashMap<>();

    public static KeyMapping resolve(String name) {
        KeyMapping mapping = KeyMapping.get(name);
        if (mapping == null) {
            throw new IllegalArgumentException("Unknown key mapping: " + name);
        }
        return mapping;
    }

    public void press(KeyMapping mapping) {
        mapping.setDown(true);
        held.put(mapping.getName(), mapping);
    }

    public void release(KeyMapping mapping) {
        mapping.setDown(false);
        held.remove(mapping.getName());
    }

    public List<String> heldNames() {
        return List.copyOf(held.keySet());
    }

    public void releaseAll() {
        for (KeyMapping mapping : held.values()) {
            mapping.setDown(false);
        }
        held.clear();
    }
}
