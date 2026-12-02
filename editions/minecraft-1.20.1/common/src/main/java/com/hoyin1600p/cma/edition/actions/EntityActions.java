package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.world.WorldInspection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Entity inspection, aiming, use and attack. Tier-1 parity with the Forge line; registered from {@link ActionCatalog#standard()}. */
public final class EntityActions {
    private EntityActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("world.aim.entity", "world", false, "Aim at a loaded entity.",
                arguments -> {
                    UUID uuid = arguments.uuid("uuid");
                    return SimpleAction.immediate("world.aim.entity", "Aim at entity " + uuid, context -> {
                        var minecraft = context.minecraft();
                        var player = Describe.requirePlayer(minecraft);
                        Entity entity = WorldInspection.findEntity(minecraft.level, uuid)
                                .orElseThrow(() -> new IllegalArgumentException("Loaded entity not found: " + uuid));
                        ViewActions.lookAt(player, entity.getBoundingBox().getCenter());
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("target", WorldInspection.entity(player, entity));
                        data.put("yaw", player.getYRot());
                        data.put("pitch", player.getXRot());
                        data.put("crosshair", WorldInspection.crosshair(minecraft, GameTarget.current(minecraft, player)));
                        return ActionOutcome.success("Aimed at entity", data);
                    });
                }, required("uuid", "uuid", "Entity UUID."));
        builder.add("world.inspect.entities", "world", true, "Scan loaded entities around the player.",
                EntityActions::inspect,
                optional("selector", "string", "*", "Registry ID or wildcard."),
                required("radius", "number", "Loaded-entity radius; maximum 128.").atLeast(0),
                optional("limit", "integer", 256, "Maximum records; safety cap 256.").range(1, 4096));
        builder.add("world.use.entity", "world", false, "Use a freshly verified crosshair entity.",
                arguments -> interact(arguments, false),
                required("expectedId", "string", "Expected entity registry ID."),
                optional("uuid", "uuid", null, "Optional exact entity UUID."));
        builder.add("world.attack.entity", "world", false, "Attack a freshly verified crosshair entity.",
                arguments -> interact(arguments, true),
                required("expectedId", "string", "Expected entity registry ID."),
                optional("uuid", "uuid", null, "Optional exact entity UUID."));
    }

    private static SimpleAction inspect(Arguments arguments) {
        String selector = arguments.string("selector");
        ResourceLocation requested = selector == null || selector.isBlank() || selector.equals("*")
                ? null : parseResourceLocation(selector);
        double radius = arguments.number("radius");
        int limit = arguments.integer("limit");
        if (radius > 128 || limit > 256) {
            throw new IllegalArgumentException("Entity inspection is limited to radius 128 and 256 records");
        }
        return SimpleAction.immediate("world.inspect.entities", "Inspect entities " + selector, context -> {
            var minecraft = context.minecraft();
            var player = Describe.requirePlayer(minecraft);
            Comparator<Entity> distance = Comparator.comparingDouble(player::distanceToSqr);
            PriorityQueue<Entity> nearest = new PriorityQueue<>(distance.reversed());
            for (Entity entity : minecraft.level.entitiesForRendering()) {
                if (entity == player || entity.distanceToSqr(player) > radius * radius
                        || requested != null && !requested.toString().equals(WorldInspection.entityId(entity))) {
                    continue;
                }
                if (nearest.size() < limit) {
                    nearest.add(entity);
                } else if (distance.compare(entity, nearest.peek()) < 0) {
                    nearest.poll();
                    nearest.add(entity);
                }
            }
            var sorted = new ArrayList<>(nearest);
            sorted.sort(distance);
            var entities = sorted.stream().map(entity -> WorldInspection.entity(player, entity)).toList();
            return ActionOutcome.success("Inspected " + entities.size() + " nearby entity(s)",
                    Map.of("selector", selector, "radius", radius, "limit", limit,
                            "returned", entities.size(), "entities", entities));
        });
    }

    private static ResourceLocation parseResourceLocation(String value) {
        ResourceLocation parsed = ResourceLocation.tryParse(value);
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid resource location: " + value);
        }
        return parsed;
    }

    private static SimpleAction interact(Arguments arguments, boolean attack) {
        String expectedId = parseResourceLocation(arguments.string("expectedId")).toString();
        UUID expectedUuid = arguments.uuid("uuid");
        String action = attack ? "world.attack.entity" : "world.use.entity";
        return new SimpleAction(action, (attack ? "Attack " : "Use ") + expectedId, context -> {
            var minecraft = context.minecraft();
            var player = Describe.requirePlayer(minecraft);
            if (ClientCompat.screen(minecraft) != null) {
                throw new IllegalStateException("Close the current screen before world interaction");
            }
            if (minecraft.gameMode == null) {
                throw new IllegalStateException("No game mode is available for world interaction");
            }
            HitResult hit = GameTarget.current(minecraft, player);
            if (!(hit instanceof EntityHitResult entityHit) || hit.getType() != HitResult.Type.ENTITY) {
                throw new IllegalStateException("Expected an entity crosshair target, found "
                        + (hit == null ? "unavailable" : hit.getType()));
            }
            Entity entity = entityHit.getEntity();
            String actual = WorldInspection.entityId(entity);
            if (!actual.equals(expectedId)) {
                throw new IllegalStateException("Expected entity " + expectedId + ", found " + actual);
            }
            if (expectedUuid != null && !expectedUuid.equals(entity.getUUID())) {
                throw new IllegalStateException("Expected entity UUID " + expectedUuid + ", crosshair is on " + entity.getUUID());
            }
            UUID interactedUuid = entity.getUUID();
            var level = minecraft.level;
            Map<String, Object> before = WorldInspection.entity(player, entity);
            // Dispatch against the exact freshly verified hit, without a later key click retargeting it.
            if (attack) {
                minecraft.gameMode.attack(player, entity);
                player.swing(InteractionHand.MAIN_HAND);
            } else {
                var result = minecraft.gameMode.interactAt(player, entity, entityHit, InteractionHand.MAIN_HAND);
                if (!result.consumesAction()) {
                    result = minecraft.gameMode.interact(player, entity, InteractionHand.MAIN_HAND);
                }
                if (result.consumesAction()) {
                    player.swing(InteractionHand.MAIN_HAND);
                }
            }
            return new ActionRun() {
                private int elapsedTicks;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    if (++elapsedTicks < 2) {
                        return null;
                    }
                    var current = tickContext.minecraft();
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("expectedId", expectedId);
                    data.put("interaction", attack ? "attack_entity" : "use_entity");
                    data.put("key", attack ? "key.attack" : "key.use");
                    data.put("before", before);
                    data.put("settleTicks", elapsedTicks);
                    var screen = ClientCompat.screen(current);
                    data.put("screenOpened", screen == null ? "" : screen.getClass().getName());
                    data.put("after", current.player == null || current.level != level
                            ? Map.of("available", false)
                            : WorldInspection.findEntity(current.level, interactedUuid)
                                    .map(value -> WorldInspection.entity(current.player, value))
                                    .orElseGet(() -> Map.of("present", false, "uuid", interactedUuid.toString())));
                    return ActionOutcome.success("Dispatched verified world interaction", data);
                }
            };
        });
    }
}
