package com.hoyin1600p.cma.edition.input;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.ItemStack;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** Full synchronized-menu fingerprint and stack guards for vanilla menu packets. */
public final class MenuSnapshot {
    private MenuSnapshot() { }

    public static String fingerprint(Minecraft minecraft) {
        var menu = minecraft.player.containerMenu;
        StringBuilder value = new StringBuilder(menu.getClass().getName()).append('|').append(menu.containerId)
                .append('|').append(menu.getStateId()).append('|').append(stack(minecraft, menu.getCarried()));
        for (int index = 0; index < menu.slots.size(); index++) {
            var slot = menu.slots.get(index);
            value.append('\n').append(index).append('|').append(slot.getContainerSlot()).append('|')
                    .append(slot.isActive()).append('|').append(stack(minecraft, slot.getItem()));
        }
        return hash(value.toString());
    }

    public static Map<String, Object> stack(Minecraft minecraft, ItemStack stack) {
        Map<String, Object> value = new LinkedHashMap<>();
        boolean empty = stack.isEmpty();
        value.put("itemId", itemId(stack));
        value.put("count", empty ? 0 : stack.getCount());
        value.put("damage", empty ? 0 : stack.getDamageValue());
        value.put("maxDamage", empty ? 0 : stack.getMaxDamage());
        value.put("maxStackSize", empty ? 0 : stack.getMaxStackSize());
        value.put("name", empty ? "" : stack.getHoverName().getString());
        value.put("customName", !empty && stack.has(DataComponents.CUSTOM_NAME));
        value.put("enchanted", !empty && stack.isEnchanted());
        JsonObject components = new JsonObject();
        if (!empty) {
            JsonElement encoded = ItemStack.CODEC.encodeStart(RegistryOps.create(JsonOps.INSTANCE,
                    minecraft.level.registryAccess()), stack).getOrThrow();
            if (encoded.isJsonObject() && encoded.getAsJsonObject().has("components")) {
                components = encoded.getAsJsonObject().getAsJsonObject("components");
            }
        }
        value.put("hasTag", !components.isEmpty());
        value.put("nbtSnbt", components.isEmpty() ? "" : components.toString());
        value.put("nbt", components);
        return value;
    }

    public static String itemId(ItemStack stack) {
        return stack.isEmpty() ? "minecraft:air" : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    public static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
