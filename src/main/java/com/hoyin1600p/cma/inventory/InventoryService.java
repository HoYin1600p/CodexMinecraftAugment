package com.hoyin1600p.cma.inventory;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.LinkedHashMap;
import java.util.Map;

public final class InventoryService {
    private InventoryService() {
    }

    public static InventorySnapshot inspect(Minecraft minecraft) {
        String screenClass = minecraft.screen == null ? "none" : minecraft.screen.getClass().getName();
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return InventorySnapshot.unavailable(screenClass);
        }

        AbstractContainerMenu menu = player.containerMenu;
        String menuType = "none";
        try {
            ResourceLocation key = ForgeRegistries.CONTAINERS.getKey(menu.getType());
            menuType = key == null ? "unknown" : key.toString();
        } catch (UnsupportedOperationException ignored) {
            // The vanilla player inventory menu deliberately has no registered MenuType.
        }

        ItemStack carried = menu.getCarried();
        List<InventorySnapshot.SlotInfo> slots = new ArrayList<>(menu.slots.size());
        for (int menuSlot = 0; menuSlot < menu.slots.size(); menuSlot++) {
            Slot slot = menu.slots.get(menuSlot);
            Container container = slot.container;
            slots.add(new InventorySnapshot.SlotInfo(
                    menuSlot,
                    slot.getContainerSlot(),
                    classifyRole(player.getInventory(), slot),
                    slot.getClass().getName(),
                    container.getClass().getName(),
                    slot.x,
                    slot.y,
                    safely(slot::isActive),
                    safely(() -> slot.mayPickup(player)),
                    safely(() -> slot.mayPlace(carried)),
                    describe(slot.getItem())
            ));
        }

        String fingerprint = fingerprint(menu, carried, slots);
        return new InventorySnapshot(
                true,
                screenClass,
                menu.getClass().getName(),
                menuType,
                menu.containerId,
                menu.getStateId(),
                player.getInventory().selected,
                describe(player.getInventory().getSelected()),
                describe(carried),
                List.copyOf(slots),
                fingerprint
        );
    }

    private static String classifyRole(Inventory inventory, Slot slot) {
        if (slot instanceof ResultSlot || slot.container instanceof ResultContainer) {
            return "crafting_output";
        }
        if (slot.container instanceof CraftingContainer) {
            return "crafting_input";
        }
        if (slot.container == inventory) {
            int index = slot.getContainerSlot();
            if (index >= 0 && index <= 8) {
                return "hotbar";
            }
            if (index >= 9 && index <= 35) {
                return "player_main";
            }
            if (index >= 36 && index <= 39) {
                return "armor";
            }
            if (index == 40) {
                return "offhand";
            }
            return "player_other";
        }

        String simpleName = slot.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
        if (simpleName.contains("result") || simpleName.contains("output")) {
            return "container_output";
        }
        if (simpleName.contains("fuel")) {
            return "fuel";
        }
        return "container";
    }

    public static InventorySnapshot.StackInfo describe(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return InventorySnapshot.StackInfo.empty();
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        CompoundTag tag = stack.getTag();
        return new InventorySnapshot.StackInfo(
                key == null ? "unknown" : key.toString(),
                stack.getCount(),
                stack.getDamageValue(),
                stack.getMaxDamage(),
                stack.getMaxStackSize(),
                stack.getHoverName().getString(),
                stack.hasCustomHoverName(),
                stack.isEnchanted(),
                tag != null,
                tag == null ? "" : tag.toString(),
                tag == null ? Map.of() : structuredNbt(tag)
        );
    }

    static Map<String, Object> structuredNbt(CompoundTag tag) {
        Map<String, Object> values = new LinkedHashMap<>();
        tag.getAllKeys().stream().sorted(Comparator.naturalOrder()).forEach(key -> {
            Tag value = tag.get(key);
            if (value != null) {
                values.put(key, structuredNbtValue(value));
            }
        });
        return Map.copyOf(values);
    }

    private static Object structuredNbtValue(Tag tag) {
        if (tag instanceof CompoundTag compound) {
            return structuredNbt(compound);
        }
        if (tag instanceof ListTag list) {
            List<Object> values = new ArrayList<>(list.size());
            for (Tag value : list) {
                values.add(structuredNbtValue(value));
            }
            return List.copyOf(values);
        }
        if (tag instanceof ByteArrayTag bytes) {
            byte[] source = bytes.getAsByteArray();
            List<Byte> values = new ArrayList<>(source.length);
            for (byte value : source) {
                values.add(value);
            }
            return List.copyOf(values);
        }
        if (tag instanceof IntArrayTag integers) {
            return java.util.Arrays.stream(integers.getAsIntArray()).boxed().toList();
        }
        if (tag instanceof LongArrayTag longs) {
            return java.util.Arrays.stream(longs.getAsLongArray()).boxed().toList();
        }
        if (tag instanceof NumericTag number) {
            return number.getAsNumber();
        }
        if (tag instanceof StringTag string) {
            return string.getAsString();
        }
        return tag.toString();
    }

    public static Map<String, Integer> playerItemCounts(Minecraft minecraft) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (minecraft.player == null) {
            return counts;
        }
        for (ItemStack stack : minecraft.player.getInventory().items) {
            addCount(counts, stack);
        }
        for (ItemStack stack : minecraft.player.getInventory().armor) {
            addCount(counts, stack);
        }
        for (ItemStack stack : minecraft.player.getInventory().offhand) {
            addCount(counts, stack);
        }
        return Map.copyOf(counts);
    }

    private static void addCount(Map<String, Integer> counts, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (key != null) {
            counts.merge(key.toString(), stack.getCount(), Integer::sum);
        }
    }

    private static String fingerprint(
            AbstractContainerMenu menu,
            ItemStack carried,
            List<InventorySnapshot.SlotInfo> slots
    ) {
        StringBuilder value = new StringBuilder(menu.getClass().getName())
                .append('|').append(menu.containerId)
                .append('|').append(menu.getStateId())
                .append('|').append(stackIdentity(carried));
        for (InventorySnapshot.SlotInfo slot : slots) {
            value.append('\n')
                    .append(slot.menuSlot()).append('|')
                    .append(slot.containerSlot()).append('|')
                    .append(slot.role()).append('|')
                    .append(slot.active()).append('|')
                    .append(stackIdentity(slot.stack()));
        }
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.toString().getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String stackIdentity(ItemStack stack) {
        return stackIdentity(describe(stack));
    }

    private static String stackIdentity(InventorySnapshot.StackInfo stack) {
        return stack.itemId() + '|' + stack.count() + '|' + stack.damage() + '|'
                + stack.name() + '|' + stack.customName() + '|' + stack.enchanted() + '|'
                + stack.hasTag() + '|' + stack.nbtSnbt();
    }

    private static boolean safely(BooleanSupplier operation) {
        try {
            return operation.getAsBoolean();
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
