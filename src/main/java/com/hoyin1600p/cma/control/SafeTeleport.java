package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.state.IncidentTracker;
import com.hoyin1600p.cma.state.PlayerSafety;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * teleport.safe: makes the player unable to fall (flight in creative or spectator, Slow Falling otherwise), teleports
 * them, waits until they are there and settled, and reports what they landed on, any fall, damage or death and the
 * incidents of those ticks. A plain /tp leaves a survival player falling unnoticed.
 */
public final class SafeTeleport {
    public static final String AUTO = "auto";
    public static final String FLY = "fly";
    public static final String SLOW_FALLING = "slow_falling";
    public static final String NONE = "none";
    // Slow Falling lasts this long; scripts that stay longer re-run the teleport or give it themselves
    static final int SLOW_FALLING_SECONDS = 60;
    static final double ARRIVAL_DISTANCE = 1.5D;
    // a settled player more than this far below the target has fallen
    static final double FALL_TOLERANCE_BLOCKS = 2.0D;

    private enum Stage { PROTECT, TELEPORT, ARRIVE, SETTLE }

    private SafeTeleport() {
    }

    /** The protection actually used: {@code auto} flies where flight is allowed and slow-falls elsewhere. */
    public static String chooseSafety(String requested, boolean mayFly) {
        String value = requested == null ? AUTO : requested.toLowerCase(Locale.ROOT);
        return switch (value) {
            case AUTO -> mayFly ? FLY : SLOW_FALLING;
            case FLY -> {
                if (!mayFly) {
                    throw new IllegalArgumentException("safety=fly needs a player who may fly (creative or spectator); use slow_falling or auto");
                }
                yield FLY;
            }
            case SLOW_FALLING, NONE -> value;
            default -> throw new IllegalArgumentException("safety must be auto, fly, slow_falling or none, got " + requested);
        };
    }

    /** What the agent should know about where the player ended up; empty when nothing is wrong. */
    public static List<String> warnings(
            String safety, boolean overVoid, boolean floorKnown, int airBelow, double fellBlocks, double damage
    ) {
        List<String> warnings = new ArrayList<>();
        if (overVoid) {
            warnings.add("nothing solid below down to the bottom of the world (void)");
        }
        else if (!floorKnown && airBelow >= PlayerSafety.FLOOR_SEARCH_BLOCKS) {
            warnings.add("no floor within " + PlayerSafety.FLOOR_SEARCH_BLOCKS + " blocks below");
        }
        else if (!floorKnown) {
            warnings.add("the blocks below are not loaded yet");
        }
        if (airBelow > 0 && !FLY.equals(safety)) {
            warnings.add(airBelow + " open blocks below the feet: the player will drop when the protection ends");
        }
        if (fellBlocks > FALL_TOLERANCE_BLOCKS) {
            warnings.add(String.format(Locale.ROOT, "fell %.1f blocks below the target", fellBlocks));
        }
        if (damage > 0.0D) {
            warnings.add(String.format(Locale.ROOT, "took %.1f damage", damage));
        }
        return warnings;
    }

    public static String teleportCommand(String dimension, double x, double y, double z, float yaw, float pitch) {
        String tp = String.format(Locale.ROOT, "tp @s %.6f %.6f %.6f %.3f %.3f", x, y, z, yaw, pitch);
        return dimension == null || dimension.isBlank() ? "/" + tp : "/execute in " + dimension.trim() + " run " + tp;
    }

    public static ControlAction action(
            double x, double y, double z, float yaw, float pitch, String dimension, String safety,
            int settleTicks, int timeoutTicks
    ) {
        int settle = Math.max(0, Math.min(200, settleTicks));
        int timeout = Math.max(20, Math.min(1200, timeoutTicks));
        String description = String.format(Locale.ROOT, "Teleport safely to %.2f %.2f %.2f%s", x, y, z,
                dimension == null || dimension.isBlank() ? "" : " in " + dimension);
        return new ControlAction() {
            @Override
            public String type() {
                return "teleport_safe";
            }

            @Override
            public String describe() {
                return description;
            }

            @Override
            public ActionExecution start(ControlContext context) throws Exception {
                LocalPlayer player = requirePlayer(context.minecraft());
                String chosen = chooseSafety(safety, player.getAbilities().mayfly);
                float healthBefore = player.getHealth();
                long incidentsBefore = IncidentTracker.CLIENT.latestSequence();
                return new ActionExecution() {
                    private Stage stage = Stage.PROTECT;
                    private ActionExecution command;
                    private int elapsed;
                    private int settled;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) throws Exception {
                        elapsed++;
                        Minecraft minecraft = tickContext.minecraft();
                        LocalPlayer current = minecraft.player;
                        if (current == null || minecraft.level == null) {
                            return result(false, "The player left the world during the teleport", minecraft, chosen);
                        }
                        if (current.isDeadOrDying()) {
                            return result(false, "The player died during the teleport", minecraft, chosen);
                        }
                        if (elapsed > timeout) {
                            return result(false, "The player did not arrive within " + timeout + " ticks", minecraft, chosen);
                        }
                        return switch (stage) {
                            case PROTECT -> protect(tickContext, current);
                            case TELEPORT -> runTeleport(tickContext);
                            case ARRIVE -> arrive(minecraft, current);
                            case SETTLE -> settleTick(minecraft, current);
                        };
                    }

                    private ActionOutcome protect(ControlContext tickContext, LocalPlayer current) throws Exception {
                        if (FLY.equals(chosen)) {
                            makeFly(current);
                            stage = Stage.TELEPORT;
                            return null;
                        }
                        if (NONE.equals(chosen)) {
                            stage = Stage.TELEPORT;
                            return null;
                        }
                        ActionOutcome outcome = runCommand(tickContext, String.format(Locale.ROOT,
                                "/effect give @s minecraft:slow_falling %d 0 true", SLOW_FALLING_SECONDS));
                        if (outcome == null) {
                            return null;
                        }
                        if (!outcome.success()) {
                            return result(false, "Could not give Slow Falling before the teleport: " + outcome.message(),
                                    tickContext.minecraft(), chosen);
                        }
                        stage = Stage.TELEPORT;
                        return null;
                    }

                    private ActionOutcome runTeleport(ControlContext tickContext) throws Exception {
                        ActionOutcome outcome = runCommand(tickContext, teleportCommand(dimension, x, y, z, yaw, pitch));
                        if (outcome == null) {
                            return null;
                        }
                        if (!outcome.success()) {
                            return result(false, "The teleport command failed: " + outcome.message(),
                                    tickContext.minecraft(), chosen);
                        }
                        stage = Stage.ARRIVE;
                        return null;
                    }

                    private ActionOutcome arrive(Minecraft minecraft, LocalPlayer current) {
                        boolean rightDimension = dimension == null || dimension.isBlank()
                                || minecraft.level.dimension().location().toString().equals(dimension.trim());
                        if (rightDimension && current.position().distanceTo(new net.minecraft.world.phys.Vec3(x, y, z)) <= ARRIVAL_DISTANCE) {
                            if (FLY.equals(chosen)) {
                                // a dimension change resets the client's flight
                                makeFly(current);
                            }
                            stage = Stage.SETTLE;
                        }
                        return null;
                    }

                    private ActionOutcome settleTick(Minecraft minecraft, LocalPlayer current) {
                        if (FLY.equals(chosen)) {
                            makeFly(current);
                        }
                        if (++settled < settle) {
                            return null;
                        }
                        return result(true, "Teleported", minecraft, chosen);
                    }

                    private ActionOutcome runCommand(ControlContext tickContext, String commandText) throws Exception {
                        if (command == null) {
                            command = MinecraftActions.runCommand(commandText, 40, true).start(tickContext);
                        }
                        ActionOutcome outcome = command.tick(tickContext);
                        if (outcome != null) {
                            command = null;
                        }
                        return outcome;
                    }

                    private ActionOutcome result(boolean arrived, String message, Minecraft minecraft, String used) {
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("arrived", arrived);
                        data.put("safety", used);
                        data.put("target", Map.of("x", x, "y", y, "z", z,
                                "dimension", dimension == null ? "" : dimension.trim()));
                        data.put("elapsedTicks", elapsed);
                        LocalPlayer current = minecraft.player;
                        double damage = 0.0D;
                        if (current != null && minecraft.level != null) {
                            Map<String, Object> safetyState = PlayerSafety.describe(minecraft.level, current);
                            double fell = Math.max(0.0D, y - current.getY());
                            damage = Math.max(0.0D, healthBefore - current.getHealth());
                            data.put("position", Map.of("x", current.getX(), "y", current.getY(), "z", current.getZ(),
                                    "dimension", minecraft.level.dimension().location().toString()));
                            data.put("health", current.getHealth());
                            data.putAll(safetyState);
                            data.put("warnings", warnings(used, (Boolean) safetyState.get("overVoid"),
                                    (Boolean) safetyState.get("floorKnown"), (Integer) safetyState.get("airBelow"),
                                    fell, damage));
                        }
                        data.put("incidents", IncidentTracker.CLIENT.since(incidentsBefore));
                        boolean success = arrived && current != null && !current.isDeadOrDying();
                        return new ActionOutcome(success, message, data);
                    }
                };
            }
        };
    }

    private static void makeFly(LocalPlayer player) {
        if (!player.getAbilities().flying) {
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        }
        player.fallDistance = 0.0F;
    }

    private static LocalPlayer requirePlayer(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            throw new IllegalStateException("No client player is loaded");
        }
        return minecraft.player;
    }
}
