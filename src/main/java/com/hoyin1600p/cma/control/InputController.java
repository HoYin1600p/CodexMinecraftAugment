package com.hoyin1600p.cma.control;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

public final class InputController {
    private final Set<KeyMapping> controlled = new LinkedHashSet<>();

    public Optional<KeyMapping> find(String translationKey) {
        if (translationKey == null || translationKey.isBlank()) {
            return Optional.empty();
        }
        for (KeyMapping mapping : Minecraft.getInstance().options.keyMappings) {
            if (mapping.getName().equalsIgnoreCase(translationKey)) {
                return Optional.of(mapping);
            }
        }
        return Optional.empty();
    }

    public void set(KeyMapping mapping, boolean down) {
        mapping.setDown(down);
        if (down) {
            controlled.add(mapping);
        } else {
            controlled.remove(mapping);
        }
    }

    public void click(KeyMapping mapping) {
        KeyMapping.click(mapping.getKey());
    }

    public int releaseAll() {
        int released = controlled.size();
        for (KeyMapping mapping : controlled) {
            mapping.setDown(false);
        }
        controlled.clear();
        return released;
    }

    public Set<String> controlledKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (KeyMapping mapping : controlled) {
            keys.add(mapping.getName());
        }
        return Collections.unmodifiableSet(keys);
    }

    public boolean virtualKeyDown(int code) {
        return controlled.stream().anyMatch(key -> key.isDown() &&
                key.getKey().getType() == com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM && key.getKey().getValue() == code);
    }
}
