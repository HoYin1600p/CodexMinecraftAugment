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
        SophisticatedCraftingSlots.Resolution extras = SophisticatedCraftingSlots.resolve(menu);
        List<MenuSlot> menuSlots = menuSlots(menu, player.getInventory(), extras);
        List<InventorySnapshot.SlotInfo> slots = new ArrayList<>(menuSlots.size());
        for (MenuSlot entry : menuSlots) {
            Slot slot = entry.slot();
            Container container = slot.container;
            slots.add(new InventorySnapshot.SlotInfo(
                    entry.menuSlot(),
                    slot.getContainerSlot(),
                    entry.role(),
                    slot.getClass().getName(),
                    container == null ? "none" : container.getClass().getName(),
                    slot.x,
                    slot.y,
                    safely(slot::isActive),
                    safely(() -> slot.mayPickup(player)),
                    safely(() -> slot.mayPlace(carried)),
                    describe(slot.getItem())
            ));
        }

        InventorySnapshot.SlotCoverage coverage = extras.coverage();
        String fingerprint = fingerprint(menu, carried, slots, coverage);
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
                fingerprint,
                coverage
        );
    }

    private record MenuSlot(int menuSlot, Slot slot, String role) {
    }

    /**
     * Base {@code menu.slots} in order with their resolved wire IDs, then validated adapter slots by ascending ID;
     * shared by inspect, fingerprint and click so listed and clicked IDs always name the same slot.
     */
    private static List<MenuSlot> menuSlots(AbstractContainerMenu menu, Inventory inventory,
                                            SophisticatedCraftingSlots.Resolution extras) {
        List<MenuSlot> result = new ArrayList<>(extras.base().size() + extras.slots().size());
        for (SophisticatedCraftingSlots.BaseSlot entry : extras.base()) {
            result.add(new MenuSlot(entry.menuSlot(), entry.slot(), classifyRole(inventory, entry.slot())));
        }
        for (SophisticatedCraftingSlots.ExtraSlot extra : extras.slots()) {
            result.add(new MenuSlot(extra.menuSlot(), extra.slot(), extra.role()));
        }
        return result;
    }

    /**
     * The slot a guarded click with this wire ID reaches: a base menu slot, or a visible adapter-validated extra slot.
     * Returns {@code null} for any other ID, hidden tab slots, or menus whose ID mapping failed validation, so clicks
     * never reach unvalidated indexes.
     */
    static Slot clickableSlot(AbstractContainerMenu menu, int slotIndex) {
        return SophisticatedCraftingSlots.resolve(menu).slotFor(slotIndex);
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

    /**
     * Token-lean view of a snapshot for agents: non-empty slots only, no Java class names or GUI coordinates,
     * and NBT once (SNBT). The fingerprint, menu ID and slot indexes needed for guarded clicks are kept.
     */
    public static Map<String, Object> compact(InventorySnapshot snapshot) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("available", snapshot.available());
        result.put("menuType", snapshot.menuType());
        result.put("menuId", snapshot.menuId());
        result.put("stateId", snapshot.stateId());
        result.put("fingerprint", snapshot.fingerprint());
        result.put("selectedHotbarSlot", snapshot.selectedHotbarSlot());
        if (!isEmpty(snapshot.selectedHotbarStack())) {
            result.put("selected", compactStack(snapshot.selectedHotbarStack()));
        }
        if (!isEmpty(snapshot.carried())) {
            result.put("carried", compactStack(snapshot.carried()));
        }
        List<Map<String, Object>> slots = new ArrayList<>();
        Map<String, Integer> emptyByRole = new LinkedHashMap<>();
        for (InventorySnapshot.SlotInfo slot : snapshot.slots()) {
            if (isEmpty(slot.stack())) {
                emptyByRole.merge(slot.role(), 1, Integer::sum);
                continue;
            }
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("slot", slot.menuSlot());
            value.put("containerSlot", slot.containerSlot());
            value.put("role", slot.role());
            if (!slot.active()) {
                value.put("active", false);
            }
            value.putAll(compactStack(slot.stack()));
            slots.add(value);
        }
        result.put("slotCount", snapshot.slots().size());
        result.put("slots", slots);
        result.put("emptyByRole", emptyByRole);
        InventorySnapshot.SlotCoverage coverage = snapshot.slotCoverage();
        if (coverage != null && coverage.applicable()) {
            result.put("slotCoverage", Map.of(
                    "adapter", coverage.adapter(),
                    "status", coverage.status(),
                    "reason", coverage.reason(),
                    "extraSlots", coverage.extraSlots()));
        }
        return result;
    }

    private static boolean isEmpty(InventorySnapshot.StackInfo stack) {
        return stack == null || stack.count() <= 0 || "minecraft:air".equals(stack.itemId());
    }

    private static Map<String, Object> compactStack(InventorySnapshot.StackInfo stack) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("item", stack.itemId());
        value.put("count", stack.count());
        if (stack.maxDamage() > 0) {
            value.put("damage", stack.damage());
            value.put("maxDamage", stack.maxDamage());
        }
        if (stack.customName()) {
            value.put("name", stack.name());
        }
        if (stack.enchanted()) {
            value.put("enchanted", true);
        }
        if (stack.hasTag()) {
            value.put("nbt", stack.nbtSnbt());
        }
        return value;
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

    /**
     * The same value as {@code inspect(minecraft).fingerprint()} without building slot records or structured NBT.
     * Observation polling calls this several times per second while a container screen is open.
     */
    public static String fingerprint(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return "";
        }
        AbstractContainerMenu menu = player.containerMenu;
        ItemStack carried = menu.getCarried();
        SophisticatedCraftingSlots.Resolution extras = SophisticatedCraftingSlots.resolve(menu);
        StringBuilder value = fingerprintHeader(menu, stackIdentity(carried));
        for (MenuSlot entry : menuSlots(menu, player.getInventory(), extras)) {
            Slot slot = entry.slot();
            appendFingerprintSlot(value, entry.menuSlot(), slot.getContainerSlot(),
                    entry.role(), safely(slot::isActive), stackIdentity(slot.getItem()));
        }
        appendFingerprintCoverage(value, extras.coverage());
        return sha256Hex(value);
    }

    private static String fingerprint(
            AbstractContainerMenu menu,
            ItemStack carried,
            List<InventorySnapshot.SlotInfo> slots,
            InventorySnapshot.SlotCoverage coverage
    ) {
        StringBuilder value = fingerprintHeader(menu, stackIdentity(carried));
        for (InventorySnapshot.SlotInfo slot : slots) {
            appendFingerprintSlot(value, slot.menuSlot(), slot.containerSlot(), slot.role(), slot.active(),
                    stackIdentity(slot.stack()));
        }
        appendFingerprintCoverage(value, coverage);
        return sha256Hex(value);
    }

    /** Menus without adapter coverage keep their previous fingerprint; covered menus also hash the coverage state. */
    static void appendFingerprintCoverage(StringBuilder value, InventorySnapshot.SlotCoverage coverage) {
        if (coverage.applicable()) {
            value.append("\ncoverage|")
                    .append(coverage.adapter()).append('|')
                    .append(coverage.status()).append('|')
                    .append(coverage.extraSlots());
        }
    }

    private static StringBuilder fingerprintHeader(AbstractContainerMenu menu, String carriedIdentity) {
        return new StringBuilder(menu.getClass().getName())
                .append('|').append(menu.containerId)
                .append('|').append(menu.getStateId())
                .append('|').append(carriedIdentity);
    }

    private static void appendFingerprintSlot(StringBuilder value, int menuSlot, int containerSlot, String role,
                                              boolean active, String stackIdentity) {
        value.append('\n')
                .append(menuSlot).append('|')
                .append(containerSlot).append('|')
                .append(role).append('|')
                .append(active).append('|')
                .append(stackIdentity);
    }

    private static String sha256Hex(StringBuilder value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.toString().getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    /** Identity of a live stack, equal to {@code stackIdentity(describe(stack))} without the structured NBT copy. */
    private static String stackIdentity(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return stackIdentity(InventorySnapshot.StackInfo.empty());
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        CompoundTag tag = stack.getTag();
        return stackIdentity(key == null ? "unknown" : key.toString(), stack.getCount(), stack.getDamageValue(),
                stack.getHoverName().getString(), stack.hasCustomHoverName(), stack.isEnchanted(), tag != null,
                tag == null ? "" : tag.toString());
    }

    private static String stackIdentity(InventorySnapshot.StackInfo stack) {
        return stackIdentity(stack.itemId(), stack.count(), stack.damage(), stack.name(), stack.customName(),
                stack.enchanted(), stack.hasTag(), stack.nbtSnbt());
    }

    static String stackIdentity(String itemId, int count, int damage, String name, boolean customName,
                                boolean enchanted, boolean hasTag, String nbtSnbt) {
        return itemId + '|' + count + '|' + damage + '|' + name + '|' + customName + '|' + enchanted + '|'
                + hasTag + '|' + nbtSnbt;
    }

    private static boolean safely(BooleanSupplier operation) {
        try {
            return operation.getAsBoolean();
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
