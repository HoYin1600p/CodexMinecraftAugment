package com.hoyin1600p.cma.agent;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.inventory.InventoryService;
import com.hoyin1600p.cma.world.WorldInspector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AgentActions {
    private AgentActions() {
    }

    public static ControlAction context() {
        return new ControlAction() {
            @Override
            public String type() {
                return "agent_context";
            }

            @Override
            public String describe() {
                return "Return compact agent state and next-action guidance";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> ActionOutcome.success(
                        "Captured compact agent context",
                        snapshotData(tickContext.minecraft())
                );
            }
        };
    }

    public static Map<String, Object> snapshotData(Minecraft minecraft) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("screen", minecraft.screen == null ? "none" : minecraft.screen.getClass().getName());
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            data.put("worldReady", false);
            data.put("recommendedActions", minecraft.screen instanceof net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
                    ? List.of("screen.worlds", "screen.open_world", "screen.enter_world")
                    : List.of("observe.capture", "screen.enter_world"));
            return Map.copyOf(data);
        }

        data.put("worldReady", true);
        data.put("player", Map.of(
                "x", player.getX(),
                "y", player.getY(),
                "z", player.getZ(),
                "yaw", player.getYRot(),
                "pitch", player.getXRot(),
                "gameMode", minecraft.gameMode == null ? "unknown" : minecraft.gameMode.getPlayerMode().getName(),
                "dimension", minecraft.level.dimension().location().toString(),
                "health", player.getHealth(),
                "food", player.getFoodData().getFoodLevel()
        ));
        ItemStack selected = player.getMainHandItem();
        ResourceLocation selectedId = ForgeRegistries.ITEMS.getKey(selected.getItem());
        data.put("selected", Map.of(
                "hotbarSlot", player.getInventory().selected,
                "item", selected.isEmpty() || selectedId == null ? "minecraft:air" : selectedId.toString(),
                "count", selected.getCount()
        ));
        data.put("itemCounts", InventoryService.playerItemCounts(minecraft));
        data.put("crosshair", WorldInspector.crosshair(minecraft, true));

        List<String> recommendations = new ArrayList<>();
        if (minecraft.screen != null) {
            recommendations.add("screen.close");
            recommendations.add("inventory.inspect");
            recommendations.add("recipe.plan");
            recommendations.add("recipe.craft");
        } else {
            recommendations.add("world.find.nearest");
            recommendations.add("baritone.goto");
            recommendations.add("world.aim.block");
            recommendations.add("world.mine.block");
            recommendations.add("world.harvest.tree");
            recommendations.add("inventory.select");
        }
        data.put("recommendedActions", List.copyOf(recommendations));
        return Map.copyOf(data);
    }
}
