package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

final class ViewActions {
    private static final int TELEPORT_CONFIRMATION_TICKS = 100;
    private static final double TELEPORT_TOLERANCE = 0.05;

    private ViewActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("look", "view", false, "Set absolute player yaw and pitch.",
                arguments -> {
                    float yaw = (float) arguments.number("yaw");
                    float pitch = (float) arguments.number("pitch");
                    return SimpleAction.immediate("look", "Look yaw=" + yaw + " pitch=" + pitch, context -> {
                        LocalPlayer player = Describe.requirePlayer(context.minecraft());
                        setRotation(player, yaw, pitch);
                        return ActionOutcome.success("View set", rotation(player));
                    });
                },
                required("yaw", "number", "Minecraft yaw."),
                required("pitch", "number", "Pitch.").range(-90, 90));
        builder.add("world.turn", "world", false, "Turn relative to the current view.",
                arguments -> {
                    float yawDelta = (float) arguments.number("yawDelta");
                    float pitchDelta = (float) arguments.number("pitchDelta");
                    return SimpleAction.immediate("world.turn", "Turn by " + yawDelta + "/" + pitchDelta, context -> {
                        LocalPlayer player = Describe.requirePlayer(context.minecraft());
                        setRotation(player, player.getYRot() + yawDelta, Mth.clamp(player.getXRot() + pitchDelta, -90.0F, 90.0F));
                        return ActionOutcome.success("View turned", rotation(player));
                    });
                },
                required("yawDelta", "number", "Relative yaw."),
                optional("pitchDelta", "number", 0.0, "Relative pitch."));
        builder.add("world.look", "world", false,
                "Look at an exact world-space point from the eye position; use it to aim at a precise part of a face.",
                arguments -> {
                    Vec3 target = new Vec3(arguments.number("x"), arguments.number("y"), arguments.number("z"));
                    return SimpleAction.immediate("world.look", "Look at " + target, context -> {
                        LocalPlayer player = Describe.requirePlayer(context.minecraft());
                        lookAt(player, target);
                        Map<String, Object> data = rotation(player);
                        data.put("target", Describe.vector(target));
                        return ActionOutcome.success("Looking at point", data);
                    });
                },
                required("x", "number", "World X."),
                required("y", "number", "World Y."),
                required("z", "number", "World Z."));
        builder.add("teleport", "movement", false,
                "Request a server-authoritative /tp and wait until the client position matches.",
                arguments -> teleport(
                        arguments.number("x"), arguments.number("y"), arguments.number("z"),
                        (float) arguments.number("yaw"), (float) arguments.number("pitch")),
                required("x", "number", "X coordinate."),
                required("y", "number", "Y coordinate."),
                required("z", "number", "Z coordinate."),
                required("yaw", "number", "Final yaw."),
                required("pitch", "number", "Final pitch.").range(-90, 90));
    }

    static void lookAt(LocalPlayer player, Vec3 target) {
        Vec3 delta = target.subtract(player.getEyePosition());
        double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        float yaw = (float) (Mth.atan2(delta.z, delta.x) * Mth.RAD_TO_DEG) - 90.0F;
        float pitch = (float) -(Mth.atan2(delta.y, horizontal) * Mth.RAD_TO_DEG);
        setRotation(player, yaw, Mth.clamp(pitch, -90.0F, 90.0F));
    }

    static void setRotation(LocalPlayer player, float yaw, float pitch) {
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = yaw;
        player.xRotO = pitch;
        player.setYHeadRot(yaw);
    }

    private static Map<String, Object> rotation(LocalPlayer player) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("yaw", player.getYRot());
        data.put("pitch", player.getXRot());
        return data;
    }

    private static SimpleAction teleport(double x, double y, double z, float yaw, float pitch) {
        String command = String.format(Locale.ROOT, "tp @s %.4f %.4f %.4f %.3f %.3f", x, y, z, yaw, pitch);
        Vec3 target = new Vec3(x, y, z);
        return new SimpleAction("teleport", "Teleport to " + target, context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            if (!player.commandUnsigned(command)) {
                player.commandSigned(command, null);
            }
            return new ActionRun() {
                private int elapsedTicks;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    LocalPlayer current = Describe.requirePlayer(tickContext.minecraft());
                    if (current.position().distanceTo(target) <= TELEPORT_TOLERANCE) {
                        Map<String, Object> data = rotation(current);
                        data.put("position", Describe.vector(current.position()));
                        return ActionOutcome.success("Teleport confirmed", data);
                    }
                    if (++elapsedTicks >= TELEPORT_CONFIRMATION_TICKS) {
                        return new ActionOutcome(false, "Client position did not reach the teleport target",
                                Map.of("position", Describe.vector(current.position()), "target", Describe.vector(target)));
                    }
                    return null;
                }
            };
        });
    }
}
