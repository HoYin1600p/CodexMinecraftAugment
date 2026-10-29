package com.hoyin1600p.cma.actor;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The actors of the integrated server. Every method runs on the server thread; the registry forgets actors that left
 * the player list or belong to an earlier server, so a world reload starts empty.
 */
final class ActorDirector {
    private static final Map<String, ActorPlayer> ACTORS = new LinkedHashMap<>();
    private static final Map<String, String> DEPARTURES = new LinkedHashMap<>();

    private ActorDirector() {
    }

    static Map<String, Object> spawn(MinecraftServer server, UUID ownerId, String name, ActorArguments.Point position,
                                     Float yaw, Float pitch, String gameMode) {
        prune(server);
        if (ACTORS.size() >= ActorArguments.MAX_ACTORS) {
            throw new IllegalStateException("there are already " + ActorArguments.MAX_ACTORS + " actors");
        }
        if (server.getPlayerList().getPlayerByName(name) != null) {
            throw new IllegalStateException("a player named " + name + " is already in the world");
        }
        ServerPlayer owner = owner(server, ownerId);
        ServerLevel level = owner.getLevel();
        Vec3 spawn = position == null ? owner.position() : new Vec3(position.x(), position.y(), position.z());
        float spawnYaw = yaw == null ? owner.getYRot() : yaw;
        float spawnPitch = pitch == null ? 0.0F : pitch;
        ActorPlayer actor = new ActorPlayer(server, level, new GameProfile(Player.createPlayerUUID(name), name));
        server.getPlayerList().placeNewPlayer(new ActorConnection(), actor);
        actor.setGameMode(GameType.byName(gameMode));
        actor.teleportTo(level, spawn.x, spawn.y, spawn.z, spawnYaw, spawnPitch);
        actor.setYHeadRot(spawnYaw);
        ACTORS.put(key(name), actor);
        DEPARTURES.remove(key(name));
        return describe(actor);
    }

    static List<String> remove(MinecraftServer server, String name) {
        prune(server);
        List<ActorPlayer> leaving = new ArrayList<>();
        if (name == null) {
            leaving.addAll(ACTORS.values());
        } else {
            leaving.add(require(server, name));
        }
        List<String> removed = new ArrayList<>();
        for (ActorPlayer actor : leaving) {
            logOut(actor, "Removed by actor.remove");
            ACTORS.remove(key(actor.getGameProfile().getName()));
            removed.add(actor.getGameProfile().getName());
        }
        return removed;
    }

    /** Forgets the stopping server's actors so the registry does not keep its levels alive. */
    static void serverStopping(MinecraftServer server) {
        ACTORS.values().removeIf(actor -> actor.getServer() == server);
        DEPARTURES.clear();
    }

    private static void logOut(ActorPlayer actor, String reason) {
        Connection connection = actor.connection.connection;
        connection.disconnect(new TextComponent(reason));
        connection.handleDisconnection();
    }

    static List<Map<String, Object>> list(MinecraftServer server) {
        prune(server);
        List<Map<String, Object>> actors = new ArrayList<>();
        for (ActorPlayer actor : ACTORS.values()) {
            actors.add(describe(actor));
        }
        return actors;
    }

    static int move(MinecraftServer server, String name, List<ActorArguments.Point> path, ActorArguments.Gait gait) {
        List<Vec3> route = new ArrayList<>(path.size());
        for (ActorArguments.Point point : path) {
            route.add(new Vec3(point.x(), point.y(), point.z()));
        }
        return require(server, name).controller().move(route, gait);
    }

    /** The task of a move, or null while it runs; {@code superseded} once a later move replaced it. */
    static Map<String, Object> moveResult(MinecraftServer server, String name, int generation) {
        ActorPlayer actor = require(server, name);
        ActorController controller = actor.controller();
        if (controller.moveGeneration() != generation) {
            return Map.of("task", "superseded");
        }
        if (controller.task() == ActorController.Task.MOVING) {
            return null;
        }
        return describe(actor);
    }

    static Map<String, Object> stop(MinecraftServer server, String name) {
        ActorPlayer actor = require(server, name);
        actor.controller().stop();
        return describe(actor);
    }

    static Map<String, Object> look(MinecraftServer server, String name, Float yaw, Float pitch,
                                    ActorArguments.Point position, UUID entity, boolean clear, float turnRate) {
        ActorPlayer actor = require(server, name);
        ActorController controller = actor.controller();
        controller.turnRate(turnRate);
        if (clear) {
            controller.clearLook();
        } else if (entity != null) {
            requireEntity(actor, entity);
            controller.lookAt(entity);
        } else if (position != null) {
            controller.lookAt(new Vec3(position.x(), position.y(), position.z()));
        } else if (yaw != null) {
            controller.lookAt(yaw, pitch == null ? actor.getXRot() : pitch);
        }
        return describe(actor);
    }

    static Map<String, Object> equip(MinecraftServer server, String name, String slot, String itemId, int count) {
        ActorPlayer actor = require(server, name);
        actor.setItemSlot(EquipmentSlot.byName(slot), stack(itemId, count));
        return describe(actor);
    }

    static Map<String, Object> swing(MinecraftServer server, String name, ActorArguments.Hand hand) {
        ActorPlayer actor = require(server, name);
        actor.swing(hand(hand));
        return describe(actor);
    }

    static Map<String, Object> use(MinecraftServer server, String name, ActorArguments.Hand hand, BlockPos block,
                                   Direction face) {
        ActorPlayer actor = require(server, name);
        InteractionHand interactionHand = hand(hand);
        ItemStack held = actor.getItemInHand(interactionHand);
        InteractionResult result;
        if (block == null) {
            result = actor.gameMode.useItem(actor, actor.getLevel(), held, interactionHand);
        } else {
            BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(block).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5), face, block, false);
            result = actor.gameMode.useItemOn(actor, actor.getLevel(), held, interactionHand, hit);
        }
        if (result.shouldSwing()) {
            actor.swing(interactionHand);
        }
        Map<String, Object> data = describe(actor);
        data.put("result", result.name().toLowerCase(Locale.ROOT));
        return data;
    }

    static Map<String, Object> attack(MinecraftServer server, String name, UUID target) {
        ActorPlayer actor = require(server, name);
        Entity entity = requireEntity(actor, target);
        Float healthBefore = entity instanceof LivingEntity living ? living.getHealth() : null;
        actor.attack(entity);
        actor.swing(InteractionHand.MAIN_HAND);
        Map<String, Object> data = describe(actor);
        data.put("targetAlive", entity.isAlive());
        if (entity instanceof LivingEntity living) {
            data.put("targetHealthBefore", healthBefore);
            data.put("targetHealthAfter", living.getHealth());
        }
        return data;
    }

    static Map<String, Object> pose(MinecraftServer server, String name, Boolean sneak, UUID ride, boolean dismount) {
        ActorPlayer actor = require(server, name);
        if (sneak != null) {
            actor.controller().crouch(sneak);
        }
        if (dismount) {
            actor.stopRiding();
        }
        if (ride != null) {
            Entity vehicle = requireEntity(actor, ride);
            if (vehicle instanceof Player) {
                throw new IllegalArgumentException(name + " cannot ride a player");
            }
            if (!actor.startRiding(vehicle, true)) {
                throw new IllegalStateException(name + " cannot ride " + vehicle.getType().getRegistryName());
            }
        }
        return describe(actor);
    }

    static Map<String, Object> chat(MinecraftServer server, String name, String message) {
        ActorPlayer actor = require(server, name);
        server.getPlayerList().broadcastMessage(
                new TranslatableComponent("chat.type.text", actor.getDisplayName(), message), ChatType.CHAT,
                actor.getUUID());
        return describe(actor);
    }

    private static Map<String, Object> describe(ActorPlayer actor) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", actor.getGameProfile().getName());
        data.put("uuid", actor.getUUID().toString());
        data.put("dimension", actor.getLevel().dimension().location().toString());
        data.put("x", actor.getX());
        data.put("y", actor.getY());
        data.put("z", actor.getZ());
        data.put("yaw", actor.getYRot());
        data.put("pitch", actor.getXRot());
        data.put("health", actor.getHealth());
        data.put("gameMode", actor.gameMode.getGameModeForPlayer().getName());
        data.put("riding", actor.getVehicle() == null ? null : actor.getVehicle().getUUID().toString());
        data.putAll(actor.controller().describe());
        return data;
    }

    /** Forgets actors that left or belong to another server, and logs out actors that died (they cannot respawn). */
    private static void prune(MinecraftServer server) {
        Iterator<ActorPlayer> iterator = ACTORS.values().iterator();
        while (iterator.hasNext()) {
            ActorPlayer actor = iterator.next();
            String name = actor.getGameProfile().getName();
            if (actor.getServer() != server || server.getPlayerList().getPlayer(actor.getUUID()) != actor) {
                iterator.remove();
                DEPARTURES.put(key(name), name + " left the world");
            } else if (actor.isDeadOrDying() || actor.isRemoved()) {
                iterator.remove();
                logOut(actor, "Died");
                DEPARTURES.put(key(name), name + " died and was logged out; spawn it again");
            }
        }
    }

    private static ActorPlayer require(MinecraftServer server, String name) {
        prune(server);
        ActorPlayer actor = ACTORS.get(key(name));
        if (actor == null) {
            String departure = DEPARTURES.get(key(name));
            throw new IllegalArgumentException(departure != null ? departure : "no actor named " + name);
        }
        return actor;
    }

    private static ServerPlayer owner(MinecraftServer server, UUID ownerId) {
        ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
        if (owner == null) {
            throw new IllegalStateException("the local player is not on the integrated server yet");
        }
        return owner;
    }

    private static Entity requireEntity(ActorPlayer actor, UUID uuid) {
        Entity entity = actor.getLevel().getEntity(uuid);
        if (entity == null) {
            throw new IllegalArgumentException("no entity " + uuid + " in " + actor.getGameProfile().getName()
                    + "'s dimension");
        }
        return entity;
    }

    private static ItemStack stack(String itemId, int count) {
        if (itemId.equals("air") || itemId.equals("minecraft:air")) {
            return ItemStack.EMPTY;
        }
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : ForgeRegistries.ITEMS.getValue(id);
        if (item == null || !id.equals(item.getRegistryName())) {
            throw new IllegalArgumentException("unknown item " + itemId);
        }
        ItemStack stack = new ItemStack(item);
        stack.setCount(Math.min(count, stack.getMaxStackSize()));
        return stack;
    }

    private static InteractionHand hand(ActorArguments.Hand hand) {
        return hand == ActorArguments.Hand.OFF ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
