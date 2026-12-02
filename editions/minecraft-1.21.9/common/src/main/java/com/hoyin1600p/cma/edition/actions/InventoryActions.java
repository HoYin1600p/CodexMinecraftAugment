package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.input.MenuSnapshot;
import com.hoyin1600p.cma.observation.GuiProbe;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.JsonOps;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

final class InventoryActions {
    private static final int HOTBAR_SIZE = 9;
    private static final int MAIN_INVENTORY_END = 36;
    private static final int INVENTORY_MENU_HOTBAR_START = 36;
    private static final int SELECTION_CONFIRMATION_TICKS = 40;

    private InventoryActions() {
    }

    private static SimpleAction tooltip(Integer slot, Integer menuSlot, Boolean held, String item, boolean advanced,
                                        int modifiers) {
        GuiProbe.TooltipRequest request = GuiProbe.tooltipRequest(slot, menuSlot, held, item, advanced);
        GuiProbe.ItemSpec spec = request.source() == GuiProbe.Source.ITEM ? GuiProbe.parseItem(request.item()) : null;
        return SimpleAction.immediate("inventory.tooltip", "Read tooltip of " + request.describe(), context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            var registries = context.minecraft().level.registryAccess();
            ItemStack stack = switch (request.source()) {
                case SLOT -> player.getInventory().getItem(request.index());
                case MENU_SLOT -> {
                    if (request.index() >= player.containerMenu.slots.size()) {
                        throw new IllegalArgumentException("Menu slot " + request.index() + " is outside the open menu ("
                                + player.containerMenu.slots.size() + " slots)");
                    }
                    yield player.containerMenu.getSlot(request.index()).getItem();
                }
                case HELD -> player.getMainHandItem();
                case ITEM -> parseStack(registries, spec);
            };
            if (stack.isEmpty()) {
                throw new IllegalStateException("The " + request.describe() + " holds no item");
            }
            List<String> lines = new ArrayList<>();
            List<String> raw = new ArrayList<>();
            ItemStack tooltipStack = stack;
            List<Component> components = com.hoyin1600p.cma.edition.observation.SyntheticModifiers.withModifiers(modifiers,
                    () -> tooltipStack.getTooltipLines(Item.TooltipContext.of(context.minecraft().level), player,
                            advanced ? TooltipFlag.Default.ADVANCED : TooltipFlag.Default.NORMAL));
            for (Component component : components) {
                lines.add(component.getString());
                raw.add(ComponentSerialization.CODEC.encodeStart(registries.createSerializationContext(JsonOps.INSTANCE), component)
                        .getOrThrow().toString());
            }
            return ActionOutcome.success("Read " + lines.size() + " tooltip line(s)", GuiProbe.tooltipData(
                    request, BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), lines, raw, modifiers));
        });
    }

    private static ItemStack parseStack(net.minecraft.core.HolderLookup.Provider registries, GuiProbe.ItemSpec spec) {
        try {
            ItemParser.ItemResult result = new ItemParser(registries).parse(new StringReader(spec.id() + spec.data()));
            return new ItemStack(result.item(), 1, result.components());
        } catch (CommandSyntaxException exception) {
            throw new IllegalArgumentException("Invalid item: " + exception.getMessage(), exception);
        }
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("inventory.inspect", "inventory", true,
                "List the player's non-empty inventory slots (0-8 hotbar, 9-35 main) and the selected slot.",
                arguments -> SimpleAction.immediate("inventory.inspect", "Inspect inventory", context -> {
                    LocalPlayer player = Describe.requirePlayer(context.minecraft());
                    Inventory inventory = player.getInventory();
                    List<Map<String, Object>> slots = new ArrayList<>();
                    for (int slot = 0; slot < MAIN_INVENTORY_END; slot++) {
                        ItemStack stack = inventory.getItem(slot);
                        if (!stack.isEmpty()) {
                            Map<String, Object> entry = new LinkedHashMap<>();
                            entry.put("slot", slot);
                            entry.put("role", slot < HOTBAR_SIZE ? "hotbar" : "main");
                            entry.putAll(Describe.item(stack));
                            slots.add(entry);
                        }
                    }
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("selectedSlot", inventory.getSelectedSlot());
                    data.put("slots", slots);
                    data.put("menuId", player.containerMenu.containerId);
                    data.put("stateId", player.containerMenu.getStateId());
                    data.put("fingerprint", MenuSnapshot.fingerprint(context.minecraft()));
                    data.put("carried", MenuSnapshot.stack(context.minecraft(), player.containerMenu.getCarried()));
                    return ActionOutcome.success("Inventory read", data);
                }));
        builder.add("inventory.tooltip", "inventory", true,
                "Read the tooltip lines the game would show for one item, without hovering it. Give exactly one of slot, "
                        + "menuSlot, held=true or item. Returns data.item, data.count, data.lines (plain text) and "
                        + "data.linesRaw (component JSON, one string per line).",
                arguments -> tooltip(arguments.has("slot") ? arguments.integer("slot") : null,
                        arguments.has("menuSlot") ? arguments.integer("menuSlot") : null,
                        arguments.has("held") ? arguments.bool("held") : null,
                        arguments.string("item"), arguments.bool("advanced"), arguments.integer("modifiers")),
                optional("slot", "integer", null, "Player inventory slot: 0-8 hotbar, 9-35 main, 36-39 armor, 40 offhand.").range(0, 40),
                optional("menuSlot", "integer", null, "Slot index in the currently open container menu.").atLeast(0),
                optional("held", "boolean", null, "true: the main-hand stack."),
                optional("item", "string", null, "Item id with optional components, for example minecraft:stick or minecraft:diamond_sword[minecraft:lore=['\"Test lore\"']]; built client-side."),
                optional("advanced", "boolean", false, "true: advanced tooltips (F3+H), which add the registry id and durability."),
                optional("modifiers", "integer", 0, "GLFW modifier mask the lines are read with: Shift=1, Control=2, Alt=4, Super=8. "
                        + "Shift-gated lines (hold Shift for details) only appear with modifiers=1.").range(0, 15));
        builder.add("inventory.select", "inventory", false,
                "Select an item by registry ID: pick it from the hotbar, swap it in from the main inventory, "
                        + "or in creative mode create a stack in the preferred hotbar slot.",
                arguments -> select(arguments.string("item"), arguments.integer("preferredHotbarSlot")),
                required("item", "string", "Item registry ID."),
                optional("preferredHotbarSlot", "integer", 0, "Hotbar destination when the item is not in the hotbar.")
                        .range(0, 8));
        builder.add("inventory.click", "inventory", false,
                "Dispatch a guarded vanilla menu packet; verify synchronized inventory afterward.",
                arguments -> click(arguments),
                required("menuId", "integer", "Expected synchronized menu ID.").atLeast(0),
                required("slotIndex", "integer", "Current menu slot index.").atLeast(0),
                optional("button", "integer", 0, "Menu click button.").range(0, 8),
                required("clickType", "string", "Minecraft menu click type.")
                        .oneOf("pickup", "quick_move", "swap", "clone", "throw", "quick_craft", "pickup_all"),
                optional("expectedFingerprint", "string", null, "Optional full inventory fingerprint guard."),
                optional("expectedItem", "string", null, "Optional expected slot item registry ID."),
                optional("expectedCount", "integer", null, "Optional expected slot stack count.").atLeast(0),
                optional("expectedCarriedItem", "string", null, "Optional expected carried item registry ID."));
    }

    private static SimpleAction click(Arguments arguments) {
        int menuId = arguments.integer("menuId"), slotIndex = arguments.integer("slotIndex");
        int button = arguments.integer("button");
        ClickType clickType = ClickType.valueOf(arguments.string("clickType").toUpperCase(Locale.ROOT));
        return SimpleAction.immediate("inventory.click", "Click synchronized menu slot " + slotIndex, context -> {
            var minecraft = context.minecraft();
            LocalPlayer player = Describe.requirePlayer(minecraft);
            if (minecraft.gameMode == null || minecraft.level == null) return ActionOutcome.failure("No playable client world is loaded");
            var menu = player.containerMenu;
            if (menu.containerId != menuId) return ActionOutcome.failure("Menu changed; expected ID " + menuId + " but found " + menu.containerId);
            if (slotIndex >= menu.slots.size() || menu.slots.get(slotIndex).index != slotIndex
                    || !menu.slots.get(slotIndex).isActive()) {
                return ActionOutcome.failure("Menu slot is outside the current menu or not exposed: " + slotIndex);
            }
            String expectedFingerprint = arguments.string("expectedFingerprint");
            if (expectedFingerprint != null && !expectedFingerprint.isBlank()
                    && !expectedFingerprint.equalsIgnoreCase(MenuSnapshot.fingerprint(minecraft))) {
                return ActionOutcome.failure("Inventory changed after inspection; request a fresh inventory snapshot");
            }
            ItemStack stack = menu.slots.get(slotIndex).getItem(), carried = menu.getCarried();
            String expectedItem = arguments.string("expectedItem"), expectedCarried = arguments.string("expectedCarriedItem");
            if (expectedItem != null && !expectedItem.isBlank() && !expectedItem.equals(MenuSnapshot.itemId(stack))) {
                return ActionOutcome.failure("Slot item changed; expected " + expectedItem + " but found " + MenuSnapshot.itemId(stack));
            }
            if (arguments.has("expectedCount") && arguments.integer("expectedCount") != stack.getCount()) {
                return ActionOutcome.failure("Slot count changed; expected " + arguments.integer("expectedCount") + " but found " + stack.getCount());
            }
            if (expectedCarried != null && !expectedCarried.isBlank() && !expectedCarried.equals(MenuSnapshot.itemId(carried))) {
                return ActionOutcome.failure("Carried item changed; expected " + expectedCarried + " but found " + MenuSnapshot.itemId(carried));
            }
            Map<String, Object> slotBefore = MenuSnapshot.stack(minecraft, stack), carriedBefore = MenuSnapshot.stack(minecraft, carried);
            minecraft.gameMode.handleInventoryMouseClick(menu.containerId, slotIndex, button, clickType, player);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("menuId", menuId); data.put("menuClass", menu.getClass().getName());
            data.put("slotIndex", slotIndex); data.put("button", button); data.put("clickType", clickType.name());
            data.put("dispatchRoute", "vanilla_menu_packet"); data.put("verificationRequired", true);
            data.put("customScreenHandlerInvoked", false); data.put("slotBefore", slotBefore); data.put("carriedBefore", carriedBefore);
            return ActionOutcome.success("Sent guarded inventory click", data);
        });
    }

    private static SimpleAction select(String itemId, int preferredHotbarSlot) {
        ResourceLocation identifier = ResourceLocation.tryParse(itemId);
        if (identifier == null || !BuiltInRegistries.ITEM.containsKey(identifier)) {
            throw new IllegalArgumentException("Unknown item: " + itemId);
        }
        Item item = BuiltInRegistries.ITEM.getValue(identifier);
        return new SimpleAction("inventory.select", "Select " + itemId, context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            Inventory inventory = player.getInventory();
            for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
                if (inventory.getItem(slot).is(item)) {
                    inventory.setSelectedSlot(slot);
                    return ActionRun.completed(ActionOutcome.success("Selected hotbar item",
                            Map.of("slot", slot, "source", "hotbar")));
                }
            }
            for (int slot = HOTBAR_SIZE; slot < MAIN_INVENTORY_END; slot++) {
                if (inventory.getItem(slot).is(item)) {
                    context.minecraft().gameMode.handleInventoryMouseClick(player.inventoryMenu.containerId, slot,
                            preferredHotbarSlot, ClickType.SWAP, player);
                    inventory.setSelectedSlot(preferredHotbarSlot);
                    return awaitSelection(item, preferredHotbarSlot, "main_inventory");
                }
            }
            if (!player.isCreative()) {
                throw new IllegalStateException(itemId + " is not in the inventory and the player is not in creative mode");
            }
            ItemStack stack = new ItemStack(item, item.getDefaultMaxStackSize());
            inventory.setItem(preferredHotbarSlot, stack.copy());
            context.minecraft().gameMode.handleCreativeModeItemAdd(stack, INVENTORY_MENU_HOTBAR_START + preferredHotbarSlot);
            inventory.setSelectedSlot(preferredHotbarSlot);
            return awaitSelection(item, preferredHotbarSlot, "creative");
        });
    }

    private static ActionRun awaitSelection(Item item, int slot, String source) {
        return new ActionRun() {
            private int elapsed;

            @Override
            public ActionOutcome tick(ActionContext context) {
                LocalPlayer player = Describe.requirePlayer(context.minecraft());
                if (player.getInventory().getItem(slot).is(item)) {
                    return ActionOutcome.success("Selected item", Map.of("slot", slot, "source", source));
                }
                if (++elapsed >= SELECTION_CONFIRMATION_TICKS) {
                    return ActionOutcome.failure("Hotbar slot " + slot + " did not receive the item");
                }
                return null;
            }
        };
    }
}
