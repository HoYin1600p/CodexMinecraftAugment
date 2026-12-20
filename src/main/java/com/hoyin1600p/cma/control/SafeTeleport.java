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
import java.util.Map;

import static com.hoyin1600p.cma.control.SafeTeleportRules.FLY;
import static com.hoyin1600p.cma.control.SafeTeleportRules.NONE;

/**
 * teleport.safe: makes the player unable to fall (flight in creative or spectator, Slow Falling otherwise), teleports
 * them, waits until they are there and settled, and reports what they landed on, any fall, damage or death and the
 * incidents of those ticks. A plain /tp leaves a survival player falling unnoticed. The rules are in
 * {@link SafeTeleportRules}, shared with the editions.
 */
public final class SafeTeleport {
    private enum Stage { PROTECT, TELEPORT, ARRIVE, SETTLE }

    private SafeTeleport() {
    }

    public static ControlAction action(
            double x, double y, double z, float yaw, float pitch, String dimension, String safety,
            int settleTicks, int timeoutTicks
    ) {
        String targetDimension = SafeTeleportRules.validateDimension(dimension);
        int settle = SafeTeleportRules.settleTicks(settleTicks);
        int timeout = SafeTeleportRules.timeoutTicks(timeoutTicks);
        String description = SafeTeleportRules.description(x, y, z, targetDimension);
        return new ControlAction() {
            @Override
            public String type() {
                return "teleport.safe";
            }

            @Override
            public String describe() {
                return description;
            }

            @Override
            public ActionExecution start(ControlContext context) throws Exception {
                LocalPlayer player = requirePlayer(context.minecraft());
                boolean flyingGameMode = SafeTeleportRules.isFlyingGameMode(gameModeName(context.minecraft()));
                String chosen = SafeTeleportRules.chooseSafety(safety, player.getAbilities().mayfly, flyingGameMode);
                float healthBefore = player.getHealth();
                long incidentsBefore = IncidentTracker.CLIENT.latestSequence();
                return new ActionExecution() {
                    private Stage stage = Stage.PROTECT;
                    private ActionExecution command;
                    private int elapsed;
                    private int settled;
                    private String used = chosen;
                    private String protectionRefused;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) throws Exception {
                        elapsed++;
                        Minecraft minecraft = tickContext.minecraft();
                        LocalPlayer current = minecraft.player;
                        if (current == null || minecraft.level == null) {
                            return result(false, "The player left the world during the teleport", minecraft);
                        }
                        if (current.isDeadOrDying()) {
                            return result(false, "The player died during the teleport", minecraft);
                        }
                        if (elapsed > timeout) {
                            return result(false, "The player did not arrive within " + timeout + " ticks", minecraft);
                        }
                        return switch (stage) {
                            case PROTECT -> protect(tickContext, current);
                            case TELEPORT -> runTeleport(tickContext);
                            case ARRIVE -> arrive(minecraft, current);
                            case SETTLE -> settleTick(minecraft, current);
                        };
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        ActionExecution active = command;
                        command = null;
                        cancelCommand(active, cancelContext);
                    }

                    private ActionOutcome protect(ControlContext tickContext, LocalPlayer current) throws Exception {
                        if (FLY.equals(used)) {
                            makeFly(current);
                            stage = Stage.TELEPORT;
                            return null;
                        }
                        if (NONE.equals(used)) {
                            stage = Stage.TELEPORT;
                            return null;
                        }
                        ActionOutcome outcome = runCommand(tickContext, SafeTeleportRules.slowFallingCommand());
                        if (outcome == null) {
                            return null;
                        }
                        if (!outcome.success()) {
                            if (!SafeTeleportRules.continuesWithoutSlowFalling(safety)) {
                                return result(false, "Could not give Slow Falling before the teleport: " + outcome.message(),
                                        tickContext.minecraft());
                            }
                            used = NONE;
                            protectionRefused = outcome.message();
                            stage = Stage.TELEPORT;
                            return null;
                        }
                        if (SafeTeleportRules.shouldEndFlight(used, flyingGameMode, current.getAbilities().flying)) {
                            endFlight(current);
                        }
                        stage = Stage.TELEPORT;
                        return null;
                    }

                    private ActionOutcome runTeleport(ControlContext tickContext) throws Exception {
                        ActionOutcome outcome = runCommand(tickContext,
                                SafeTeleportRules.teleportCommand(targetDimension, x, y, z, yaw, pitch));
                        if (outcome == null) {
                            return null;
                        }
                        if (!outcome.success()) {
                            return result(false, "The teleport command failed: " + outcome.message(),
                                    tickContext.minecraft());
                        }
                        stage = Stage.ARRIVE;
                        return null;
                    }

                    private ActionOutcome arrive(Minecraft minecraft, LocalPlayer current) {
                        String currentDimension = minecraft.level.dimension().location().toString();
                        double distance = current.position().distanceTo(new net.minecraft.world.phys.Vec3(x, y, z));
                        if (SafeTeleportRules.arrived(targetDimension, currentDimension, distance)) {
                            if (FLY.equals(used)) {
                                // a dimension change resets the client's flight
                                makeFly(current);
                            }
                            stage = Stage.SETTLE;
                        }
                        return null;
                    }

                    private ActionOutcome settleTick(Minecraft minecraft, LocalPlayer current) {
                        if (FLY.equals(used)) {
                            makeFly(current);
                        }
                        if (++settled < settle) {
                            return null;
                        }
                        return result(true, protectionRefused == null ? "Teleported"
                                : "Teleported without fall protection: the server refused Slow Falling", minecraft);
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

                    private ActionOutcome result(boolean arrived, String message, Minecraft minecraft) {
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("arrived", arrived);
                        data.put("safety", used);
                        if (protectionRefused != null) {
                            data.put("slowFallingRefused", protectionRefused);
                        }
                        data.put("target", Map.of("x", x, "y", y, "z", z,
                                "dimension", targetDimension));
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
                            boolean leftFlying = current.getAbilities().flying
                                    && !SafeTeleportRules.isFlyingGameMode(gameModeName(minecraft));
                            List<String> warnings = new ArrayList<>();
                            if (protectionRefused != null) {
                                warnings.add(SafeTeleportRules.slowFallingRefusedWarning(protectionRefused));
                            }
                            warnings.addAll(SafeTeleportRules.warnings(used, leftFlying,
                                    (Boolean) safetyState.get("overVoid"),
                                    (Boolean) safetyState.get("floorKnown"), (Integer) safetyState.get("airBelow"),
                                    fell, damage));
                            data.put("warnings", warnings);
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

    private static void endFlight(LocalPlayer player) {
        player.getAbilities().flying = false;
        player.onUpdateAbilities();
    }

    static void cancelCommand(ActionExecution active, ControlContext context) {
        if (active != null) {
            active.cancel(context);
        }
    }

    // the game mode controller, not the player-list entry behind LocalPlayer#isCreative, which a server can leave out
    static String gameModeName(Minecraft minecraft) {
        if (minecraft == null || minecraft.gameMode == null || minecraft.gameMode.getPlayerMode() == null) {
            return "";
        }
        return minecraft.gameMode.getPlayerMode().getName();
    }

    private static LocalPlayer requirePlayer(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            throw new IllegalStateException("No client player is loaded");
        }
        return minecraft.player;
    }
}
