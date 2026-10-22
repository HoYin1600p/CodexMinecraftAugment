package com.hoyin1600p.cma.edition.observation;

import com.hoyin1600p.cma.edition.client.ClientCompat;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Copies synchronized menu state before asynchronous observation encoding. */
final class InventoryObservation {
    private InventoryObservation() {
    }

    static Snapshot inspect(Minecraft minecraft) {
        var screen = ClientCompat.screen(minecraft);
        String screenClass = screen == null ? "none" : screen.getClass().getName();
        var player = minecraft.player;
        if (player == null) return new Snapshot(false, screenClass, "none", "none", -1, -1, -1,
                StackInfo.empty(), StackInfo.empty(), List.of(), "", Coverage.none());
        var menu = player.containerMenu;
        String menuType = "none";
        try {
            menuType = BuiltInRegistries.MENU.getKey(menu.getType()).toString();
        } catch (UnsupportedOperationException ignored) {
            // The player inventory menu has no registered MenuType.
        }
        ItemStack carried = menu.getCarried();
        List<SlotInfo> slots = new ArrayList<>(menu.slots.size());
        for (int index = 0; index < menu.slots.size(); index++) {
            Slot slot = menu.slots.get(index);
            slots.add(new SlotInfo(index, slot.getContainerSlot(), role(player.getInventory(), slot),
                    slot.getClass().getName(), slot.container == null ? "none" : slot.container.getClass().getName(),
                    slot.x, slot.y, safely(slot::isActive), safely(() -> slot.mayPickup(player)),
                    safely(() -> slot.mayPlace(carried)), describe(slot.getItem())));
        }
        StackInfo selected = describe(player.getInventory().getSelectedItem());
        StackInfo carriedInfo = describe(carried);
        String fingerprint = WidgetIdentity.hash(menu.getClass().getName() + '|' + menu.containerId + '|'
                + menu.getStateId() + '|' + selected + '|' + carriedInfo + '|' + slots);
        return new Snapshot(true, screenClass, menu.getClass().getName(), menuType, menu.containerId, menu.getStateId(),
                player.getInventory().getSelectedSlot(), selected, carriedInfo, List.copyOf(slots), fingerprint, Coverage.none());
    }

    private static String role(Inventory inventory, Slot slot) {
        if (slot instanceof ResultSlot || slot.container instanceof ResultContainer) return "crafting_output";
        if (slot.container instanceof CraftingContainer) return "crafting_input";
        if (slot.container == inventory) {
            int index = slot.getContainerSlot();
            if (index >= 0 && index <= 8) return "hotbar";
            if (index >= 9 && index <= 35) return "player_main";
            if (index >= 36 && index <= 39) return "armor";
            if (index == 40) return "offhand";
            return "player_other";
        }
        String name = slot.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (name.contains("result") || name.contains("output")) return "container_output";
        return name.contains("fuel") ? "fuel" : "container";
    }

    private static boolean safely(BooleanSupplier supplier) {
        try { return supplier.getAsBoolean(); }
        catch (RuntimeException exception) { return false; }
    }

    private static StackInfo describe(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return StackInfo.empty();
        // Custom data is the 26.x replacement for an item's arbitrary legacy NBT tag.
        var customData = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = customData == null ? null : customData.copyTag();
        return new StackInfo(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(),
                stack.getDamageValue(), stack.getMaxDamage(), stack.getMaxStackSize(), stack.getHoverName().getString(),
                stack.getCustomName() != null, stack.isEnchanted(), tag != null,
                tag == null ? "" : tag.toString(), tag == null ? Map.of() : structuredNbt(tag));
    }

    static Map<String, Object> structuredNbt(CompoundTag tag) {
        Map<String, Object> values = new LinkedHashMap<>();
        tag.keySet().stream().sorted().forEach(key -> {
            Tag value = tag.get(key);
            if (value != null) values.put(key, structuredValue(value));
        });
        return java.util.Collections.unmodifiableMap(values);
    }

    private static Object structuredValue(Tag tag) {
        if (tag instanceof CompoundTag compound) return structuredNbt(compound);
        if (tag instanceof ListTag list) {
            List<Object> values = new ArrayList<>(list.size());
            for (Tag value : list) values.add(structuredValue(value));
            return List.copyOf(values);
        }
        if (tag instanceof ByteArrayTag bytes) {
            List<Byte> values = new ArrayList<>();
            for (byte value : bytes.getAsByteArray()) values.add(value);
            return List.copyOf(values);
        }
        if (tag instanceof IntArrayTag integers) return Arrays.stream(integers.getAsIntArray()).boxed().toList();
        if (tag instanceof LongArrayTag longs) return Arrays.stream(longs.getAsLongArray()).boxed().toList();
        if (tag instanceof NumericTag number) return number.box();
        if (tag instanceof StringTag string) return string.asString().orElse("");
        return tag.toString();
    }

    record Snapshot(boolean available, String screenClass, String menuClass, String menuType, int menuId, int stateId,
                    int selectedHotbarSlot, StackInfo selectedHotbarStack, StackInfo carried, List<SlotInfo> slots,
                    String fingerprint, Coverage slotCoverage) {
    }
    record Coverage(String adapter, String status, String reason, int extraSlots) {
        static Coverage none() { return new Coverage("none", "not_applicable", "", 0); }
    }
    record SlotInfo(int menuSlot, int containerSlot, String role, String slotClass, String containerClass, int x, int y,
                    boolean active, boolean mayPickup, boolean mayPlaceCarried, StackInfo stack) {
    }
    record StackInfo(String itemId, int count, int damage, int maxDamage, int maxStackSize, String name,
                     boolean customName, boolean enchanted, boolean hasTag, String nbtSnbt, Map<String, Object> nbt) {
        static StackInfo empty() { return new StackInfo("minecraft:air", 0, 0, 0, 0, "", false, false, false, "", Map.of()); }
    }
}
