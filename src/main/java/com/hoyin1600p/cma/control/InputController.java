package com.hoyin1600p.cma.control;

import java.util.Map;
import com.hoyin1600p.cma.mixin.KeyMappingAccessor;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.ForgeHooksClient;
import org.lwjgl.glfw.GLFW;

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

    /**
     * Queues one click on this exact mapping. {@code KeyMapping.click(key)} would credit whichever mapping Forge's
     * lookup picks for the bound key, so a conflicting or unbound mapping would silently receive nothing.
     */
    public void click(KeyMapping mapping) {
        KeyMappingAccessor accessor = (KeyMappingAccessor) mapping;
        accessor.cma$setClickCount(accessor.cma$getClickCount() + 1);
    }

    /**
     * Posts Forge's {@code InputEvent.KeyInputEvent} for a keyboard-bound mapping, as {@code KeyboardHandler.keyPress}
     * does after updating key mappings, so mods that react to key events rather than polling see CMA input.
     * Skipped while a screen that does not pass events is open, matching vanilla.
     */
    public void fireKeyInput(KeyMapping mapping, int action) {
        InputConstants.Key key = mapping.getKey();
        if (key.getType() != InputConstants.Type.KEYSYM || key.getValue() == InputConstants.UNKNOWN.getValue()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen != null && !minecraft.screen.passEvents) {
            return;
        }
        int modifiers = switch (mapping.getKeyModifier()) {
            case SHIFT -> SyntheticScreenModifiers.SHIFT;
            case CONTROL -> SyntheticScreenModifiers.CONTROL;
            case ALT -> SyntheticScreenModifiers.ALT;
            default -> 0;
        };
        int scanCode = GLFW.glfwGetKeyScancode(key.getValue());
        SyntheticScreenModifiers.withModifiers(modifiers, () -> {
            ForgeHooksClient.fireKeyInput(key.getValue(), scanCode, action, modifiers);
            return null;
        });
    }

    public int releaseAll() {
        int released = controlled.size();
        for (KeyMapping mapping : controlled) {
            mapping.setDown(false);
        }
        controlled.clear();
        if (WindowInput.active()) {
            Map<String, Object> windowRelease = Minecraft.getInstance().isSameThread()
                    ? WindowInput.release(Minecraft.getInstance())
                    : WindowInput.abandon();
            released += (Integer) windowRelease.get("releasedButtons") + (Integer) windowRelease.get("releasedKeys");
        }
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
