package com.hoyin1600p.cma.edition.control;

import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import com.hoyin1600p.cma.edition.input.OwnedInput;
import com.hoyin1600p.cma.edition.mixin.input.KeyMappingClicks;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tracks every key mapping CMA holds so cancellation, reset and logout can release all of them. */
public final class HeldKeys {
    private static final String ATTACK_MAPPING = "key.attack";
    private static boolean attackHeldByCma;

    private final Map<String, KeyMapping> held = new LinkedHashMap<>();

    /** Read on the client thread by the attack-continuation mixin; written only from client-thread actions. */
    public static boolean isAttackHeldByCma() {
        return attackHeldByCma;
    }

    public static KeyMapping resolve(String name) {
        KeyMapping mapping = null;
        for (KeyMapping candidate : Minecraft.getInstance().options.keyMappings) {
            if (candidate.getName().equals(name)) {
                mapping = candidate;
                break;
            }
        }
        if (mapping == null) {
            throw new IllegalArgumentException("Unknown key mapping: " + name);
        }
        return mapping;
    }

    public void press(KeyMapping mapping) {
        mapping.setDown(true);
        held.put(mapping.getName(), mapping);
        refreshAttackHeld();
    }

    public void release(KeyMapping mapping) {
        mapping.setDown(false);
        held.remove(mapping.getName());
        refreshAttackHeld();
    }

    /** A physical press queues one click on the exact mapping, even when its binding is shared. */
    public static void click(KeyMapping mapping) {
        KeyMappingClicks clicks = (KeyMappingClicks) mapping;
        clicks.cma$setClickCount(clicks.cma$getClickCount() + 1);
    }

    public List<String> heldNames() {
        return List.copyOf(held.keySet());
    }

    public int releaseAll() {
        int released = held.size();
        for (KeyMapping mapping : held.values()) {
            mapping.setDown(false);
        }
        held.clear();
        refreshAttackHeld();
        return released + OwnedInput.releaseAll();
    }

    private void refreshAttackHeld() {
        attackHeldByCma = held.containsKey(ATTACK_MAPPING);
    }
}
