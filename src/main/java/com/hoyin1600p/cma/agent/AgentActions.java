package com.hoyin1600p.cma.agent;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.inventory.InventoryService;
import com.hoyin1600p.cma.state.PlayerSafety;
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
                    ? List.of("screen.worlds", "screen.enter_world", "screen.inspect")
                    : List.of("screen.enter_world", "screen.join_server", "screen.inspect", "state.full"));
            return Map.copyOf(data);
        }

        data.put("worldReady", true);
        Map<String, Object> playerData = new LinkedHashMap<>();
        playerData.put("x", player.getX());
        playerData.put("y", player.getY());
        playerData.put("z", player.getZ());
        playerData.put("yaw", player.getYRot());
        playerData.put("pitch", player.getXRot());
        playerData.put("gameMode", minecraft.gameMode == null ? "unknown" : minecraft.gameMode.getPlayerMode().getName());
        playerData.put("dimension", minecraft.level.dimension().location().toString());
        playerData.put("health", player.getHealth());
        playerData.put("food", player.getFoodData().getFoodLevel());
        playerData.putAll(PlayerSafety.describe(minecraft.level, player));
        data.put("player", Map.copyOf(playerData));
        ItemStack selected = player.getMainHandItem();
        ResourceLocation selectedId = ForgeRegistries.ITEMS.getKey(selected.getItem());
        data.put("selected", Map.of(
                "hotbarSlot", player.getInventory().selected,
                "item", selected.isEmpty() || selectedId == null ? "minecraft:air" : selectedId.toString(),
                "count", selected.getCount()
        ));
        data.put("itemCounts", InventoryService.playerItemCounts(minecraft));
        data.put("crosshair", WorldInspector.crosshair(minecraft, true));

        // Task-neutral semantic next steps. observe.capture stays the route whenever appearance is under test.
        List<String> recommendations = new ArrayList<>();
        if (minecraft.screen instanceof net.minecraft.client.gui.screens.DeathScreen) {
            recommendations.add("screen.respawn");
        }
        if (minecraft.screen != null) {
            recommendations.add("screen.inspect");
            if (minecraft.screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) {
                recommendations.add("inventory.inspect");
            }
            recommendations.add("observe.click_current");
            recommendations.add("screen.close");
        } else {
            recommendations.add("state.full");
            recommendations.add("world.inspect.crosshair");
            recommendations.add("world.inspect.blocks");
            recommendations.add("inventory.inspect");
        }
        recommendations.add("observe.capture");
        data.put("recommendedActions", List.copyOf(recommendations));
        return Map.copyOf(data);
    }
}
