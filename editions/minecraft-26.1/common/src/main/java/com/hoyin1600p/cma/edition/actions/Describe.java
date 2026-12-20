package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.observation.WidgetLabels;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** JSON-friendly descriptions of client state shared by state, world and assertion actions. */
final class Describe {
    private Describe() {
    }

    static LocalPlayer requirePlayer(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            throw new IllegalStateException("No playable world is loaded");
        }
        return minecraft.player;
    }

    static String blockId(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    static Map<String, Object> blockState(BlockState state) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("id", blockId(state));
        Map<String, String> properties = new TreeMap<>();
        for (Property<?> property : state.getProperties()) {
            properties.put(property.getName(), propertyValue(state, property));
        }
        value.put("properties", properties);
        return value;
    }

    static Map<String, Object> blockAt(ClientLevel level, BlockPos pos) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("pos", position(pos));
        if (!level.isLoaded(pos)) {
            value.put("loaded", false);
            return value;
        }
        value.put("loaded", true);
        value.putAll(blockState(level.getBlockState(pos)));
        return value;
    }

    static Map<String, Object> hit(Minecraft minecraft, HitResult hit) {
        Map<String, Object> value = new LinkedHashMap<>();
        if (hit == null || hit.getType() == HitResult.Type.MISS) {
            value.put("type", "miss");
            return value;
        }
        value.put("location", vector(hit.getLocation()));
        if (hit instanceof BlockHitResult blockHit) {
            value.put("type", "block");
            value.put("face", blockHit.getDirection().getSerializedName());
            value.put("block", blockAt(minecraft.level, blockHit.getBlockPos()));
        } else if (hit instanceof EntityHitResult entityHit) {
            value.put("type", "entity");
            value.put("entity", BuiltInRegistries.ENTITY_TYPE.getKey(entityHit.getEntity().getType()).toString());
            value.put("uuid", entityHit.getEntity().getUUID().toString());
        }
        return value;
    }

    static Map<String, Object> item(ItemStack stack) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        value.put("count", stack.getCount());
        value.put("name", stack.getHoverName().getString());
        return value;
    }

    static Map<String, Object> player(Minecraft minecraft) {
        Map<String, Object> value = new LinkedHashMap<>();
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            value.put("present", false);
            return value;
        }
        value.put("present", true);
        value.put("name", player.getName().getString());
        value.put("position", vector(player.position()));
        value.put("blockPos", position(player.blockPosition()));
        value.put("yaw", player.getYRot());
        value.put("pitch", player.getXRot());
        value.put("dimension", minecraft.level.dimension().identifier().toString());
        value.put("gameMode", minecraft.gameMode == null ? "unknown" : minecraft.gameMode.getPlayerMode().getName());
        value.put("health", player.getHealth());
        value.put("selectedSlot", player.getInventory().getSelectedSlot());
        value.put("selectedItem", item(player.getInventory().getSelectedItem()));
        return value;
    }

    static Map<String, Object> screen(Minecraft minecraft) {
        Screen screen = ClientCompat.screen(minecraft);
        if (screen == null) {
            return screenMap(false, "", "", 0, 0, false);
        }
        String title = WidgetLabels.text(screen.getTitle());
        return screenMap(true, screen.getClass().getName(), title == null ? "" : title,
                screen.width, screen.height, screen.isPauseScreen());
    }

    public static Map<String, Object> screenMap(
            boolean open,
            String className,
            String title,
            int width,
            int height,
            boolean pauseScreen
    ) {
        String safeClass = className == null ? "" : className;
        String safeTitle = title == null ? "" : title;
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("open", open);
        value.put("class", open ? safeClass : "");
        value.put("title", open ? safeTitle : "");
        value.put("width", open ? width : 0);
        value.put("height", open ? height : 0);
        value.put("pauseScreen", open && pauseScreen);
        return value;
    }

    static Map<String, Object> screenInspectMap(Minecraft minecraft) {
        Screen screen = ClientCompat.screen(minecraft);
        if (screen == null) {
            return screenInspectMap(false, "", "", 0, 0, false);
        }
        String title = WidgetLabels.text(screen.getTitle());
        return screenInspectMap(true, screen.getClass().getName(), title == null ? "" : title,
                screen.width, screen.height, screen.isPauseScreen());
    }

    static Map<String, Object> screenInspectMap(
            boolean open,
            String className,
            String title,
            int width,
            int height,
            boolean pauseScreen
    ) {
        String safeClass = className == null ? "" : className;
        String safeTitle = title == null ? "" : title;
        Map<String, Object> value = screenMap(open, safeClass, safeTitle, width, height, pauseScreen);
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("open", open);
        nested.put("className", open ? safeClass : "none");
        nested.put("title", open ? safeTitle : "");
        nested.put("width", open ? width : 0);
        nested.put("height", open ? height : 0);
        nested.put("pauseScreen", open && pauseScreen);
        value.put("screen", nested);
        return value;
    }

    static Map<String, Object> position(BlockPos pos) {
        return Map.of("x", pos.getX(), "y", pos.getY(), "z", pos.getZ());
    }

    static List<Double> vector(Vec3 vector) {
        return List.of(round(vector.x), round(vector.y), round(vector.z));
    }

    private static double round(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    private static <T extends Comparable<T>> String propertyValue(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }
}
