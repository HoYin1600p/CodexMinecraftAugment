package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.task.TaskContract;
import com.hoyin1600p.cma.edition.task.TaskService;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;

/** Task bracketing for agents (begin, status, complete, abort). Tier-1 parity with the Forge line; registered from {@link ActionCatalog#standard()}. */
public final class TaskActions {
    private TaskActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        TaskService service = new TaskService();
        builder.add("task.begin", "task", false, "Validate and begin a bounded task contract.", arguments -> {
            TaskContract contract = new TaskContract(arguments.string("name"), arguments.string("expectedGameMode"),
                    arguments.string("expectedDimension"), arguments.bool("requireAlive"),
                    arguments.bool("requireNoScreen"), arguments.bool("requireSurvivalDrops"),
                    arguments.number("minimumHealth"), arguments.integer("minimumFood"),
                    arguments.number("maximumDistanceFromStart"),
                    TaskContract.itemCounts(arguments.object("requiredItems"), "requiredItems"),
                    TaskContract.itemCounts(arguments.object("completionItems"), "completionItems"),
                    TaskContract.itemCounts(arguments.object("completionDeltas"), "completionDeltas"));
            return SimpleAction.immediate("task.begin", "Begin guarded task " + contract.name(), context ->
                    ActionOutcome.success("Task preflight passed", service.begin(snapshot(context.minecraft()), contract)));
        }, optional("name", "string", "unnamed", "Task name."),
                optional("expectedGameMode", "string", "", "Required game mode when non-empty."),
                optional("expectedDimension", "string", "", "Required dimension when non-empty."),
                optional("requireAlive", "boolean", true, "Require a live player."),
                optional("requireNoScreen", "boolean", true, "Require no GUI screen."),
                optional("requireSurvivalDrops", "boolean", false, "Require survival mode for item-producing work."),
                optional("minimumHealth", "number", 0.0, "Minimum health.").atLeast(0),
                optional("minimumFood", "integer", 0, "Minimum food.").atLeast(0),
                optional("maximumDistanceFromStart", "number", 0.0, "Maximum displacement; zero disables.").atLeast(0),
                optional("requiredItems", "object", Map.of(), "Required starting counts by item ID."),
                optional("completionItems", "object", Map.of(), "Required final counts by item ID."),
                optional("completionDeltas", "object", Map.of(), "Required positive item deltas by item ID."));
        builder.add("task.status", "task", true, "Read the active task contract and progress.", arguments ->
                SimpleAction.immediate("task.status", "Inspect active task contract", context ->
                        ActionOutcome.success("Inspected task status", service.status(snapshot(context.minecraft())))));
        builder.add("task.complete", "task", false, "Validate completion conditions and close the task.", arguments ->
                SimpleAction.immediate("task.complete", "Verify and complete active task", context ->
                        ActionOutcome.success("Task completion contract passed", service.complete(snapshot(context.minecraft())))));
        builder.add("task.abort", "task", false, "Abort the active task contract.", arguments ->
                SimpleAction.immediate("task.abort", "Abort active task", context ->
                        ActionOutcome.success("Aborted active task", service.abort(snapshot(context.minecraft()),
                                arguments.string("reason")))),
                optional("reason", "string", "requested", "Abort reason."));
    }

    private static TaskService.Snapshot snapshot(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
            return new TaskService.Snapshot(false, false, "", "none", "unknown", 0, 0, 0, 0, 0, Map.of());
        }
        var player = minecraft.player;
        Map<String, Integer> counts = new LinkedHashMap<>();
        var inventory = player.getInventory();
        // Count the 36 main slots once; worn armor and offhand are counted separately.
        for (int slot = 0; slot < Math.min(36, inventory.getContainerSize()); slot++) {
            addCount(counts, inventory.getItem(slot));
        }
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND}) {
            addCount(counts, player.getItemBySlot(slot));
        }
        var screen = ClientCompat.screen(minecraft);
        return new TaskService.Snapshot(true, player.isAlive(), screen == null ? "" : screen.getClass().getName(),
                minecraft.level.dimension().identifier().toString(), minecraft.gameMode.getPlayerMode().getName(),
                player.getHealth(), player.getFoodData().getFoodLevel(), player.getX(), player.getY(), player.getZ(), counts);
    }

    private static void addCount(Map<String, Integer> counts, ItemStack stack) {
        if (!stack.isEmpty()) {
            counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
        }
    }
}
