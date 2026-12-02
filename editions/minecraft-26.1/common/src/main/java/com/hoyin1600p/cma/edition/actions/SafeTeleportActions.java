package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.control.SafeTeleportRules;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.state.PlayerCompat;
import com.hoyin1600p.cma.edition.state.PlayerSafety;
import com.hoyin1600p.cma.state.IncidentTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hoyin1600p.cma.control.SafeTeleportRules.FLY;
import static com.hoyin1600p.cma.control.SafeTeleportRules.NONE;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/**
 * teleport.safe with the Forge edition's contract: makes the player unable to fall (flight in creative or spectator,
 * Slow Falling otherwise), teleports them, waits until they are there and settled, and reports what they landed on,
 * any fall, damage or death and the incidents of those ticks. The rules are shared in {@link SafeTeleportRules}.
 */
final class SafeTeleportActions {
    private static final int COMMAND_FEEDBACK_TICKS = 40;

    private enum Stage { PROTECT, TELEPORT, ARRIVE, SETTLE }

    private SafeTeleportActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("teleport.safe", "movement", false,
                "Teleport without falling: flight (creative/spectator) or Slow Falling first, then wait until the player "
                        + "is there and report the floor below, any fall, damage, death and incidents.",
                arguments -> teleportSafe(arguments.number("x"), arguments.number("y"), arguments.number("z"),
                        (float) arguments.number("yaw"), (float) arguments.number("pitch"), arguments.string("dimension"),
                        arguments.string("safety"), arguments.integer("settleTicks"), arguments.integer("timeoutTicks")),
                required("x", "number", "X coordinate."),
                required("y", "number", "Y coordinate."),
                required("z", "number", "Z coordinate."),
                required("yaw", "number", "Final yaw."),
                required("pitch", "number", "Final pitch.").range(-90, 90),
                optional("dimension", "string", "", "Target dimension id; empty keeps the current one."),
                optional("safety", "string", SafeTeleportRules.AUTO,
                        "auto flies in creative or spectator and slow-falls elsewhere (also for a survival player allowed to "
                                + "fly) and teleports unprotected, with a warning, when the server refuses Slow Falling; "
                                + "slow_falling fails then; fly forces flight; none is a plain teleport with the report.")
                        .oneOf(SafeTeleportRules.AUTO, FLY, SafeTeleportRules.SLOW_FALLING, NONE),
                optional("settleTicks", "integer", 20, "Ticks to watch the player after arriving.").range(0, 200),
                optional("timeoutTicks", "integer", 200, "Ticks allowed to arrive.").range(20, 1200));
    }

    private static SimpleAction teleportSafe(
            double x, double y, double z, float yaw, float pitch, String dimension, String safety,
            int settleTicks, int timeoutTicks
    ) {
        String targetDimension = SafeTeleportRules.validateDimension(dimension);
        int settle = SafeTeleportRules.settleTicks(settleTicks);
        int timeout = SafeTeleportRules.timeoutTicks(timeoutTicks);
        return new SimpleAction("teleport.safe", SafeTeleportRules.description(x, y, z, targetDimension), context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            boolean flyingGameMode = SafeTeleportRules.isFlyingGameMode(gameModeName(context.minecraft()));
            String chosen = SafeTeleportRules.chooseSafety(safety, context.platform().mayFly(player), flyingGameMode);
            return new SafeTeleportRun(x, y, z, yaw, pitch, targetDimension, safety, chosen, flyingGameMode, settle, timeout, player.getHealth(),
                    IncidentTracker.CLIENT.latestSequence());
        });
    }

    private static final class SafeTeleportRun implements ActionRun {
        private final double x;
        private final double y;
        private final double z;
        private final float yaw;
        private final float pitch;
        private final String dimension;
        private final String requested;
        private String chosen;
        private String protectionRefused;
        private final boolean flyingGameMode;
        private final int settle;
        private final int timeout;
        private final float healthBefore;
        private final long incidentsBefore;
        private Stage stage = Stage.PROTECT;
        private ActionRun command;
        private int elapsed;
        private int arriveTicks;
        private int settleElapsed;

        private SafeTeleportRun(double x, double y, double z, float yaw, float pitch, String dimension, String requested, String chosen,
                                boolean flyingGameMode, int settle, int timeout, float healthBefore, long incidentsBefore) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.dimension = dimension;
            this.requested = requested;
            this.chosen = chosen;
            this.flyingGameMode = flyingGameMode;
            this.settle = settle;
            this.timeout = timeout;
            this.healthBefore = healthBefore;
            this.incidentsBefore = incidentsBefore;
        }

        @Override
        public ActionOutcome tick(ActionContext context) throws Exception {
            elapsed++;
            Minecraft minecraft = context.minecraft();
            LocalPlayer current = minecraft.player;
            if (current == null || minecraft.level == null) {
                return result(false, "The player left the world during the teleport", context);
            }
            if (current.isDeadOrDying()) {
                return result(false, "The player died during the teleport", context);
            }
            if (stage != Stage.SETTLE && ++arriveTicks > timeout) {
                return result(false, "The player did not arrive within " + timeout + " ticks", context);
            }
            return switch (stage) {
                case PROTECT -> protect(context, current);
                case TELEPORT -> runTeleport(context);
                case ARRIVE -> arrive(minecraft, current);
                case SETTLE -> settleTick(context, current);
            };
        }

        @Override
        public void cancel(ActionContext context) {
            if (command != null) {
                command.cancel(context);
            }
        }

        private ActionOutcome protect(ActionContext context, LocalPlayer current) throws Exception {
            if (FLY.equals(chosen)) {
                makeFly(current);
                stage = Stage.TELEPORT;
                return null;
            }
            if (NONE.equals(chosen)) {
                stage = Stage.TELEPORT;
                return null;
            }
            ActionOutcome outcome = runCommand(context, SafeTeleportRules.slowFallingCommand());
            if (outcome == null) {
                return null;
            }
            if (!outcome.success()) {
                if (!SafeTeleportRules.continuesWithoutSlowFalling(requested)) {
                    return result(false, "Could not give Slow Falling before the teleport: " + outcome.message(), context);
                }
                chosen = NONE;
                protectionRefused = outcome.message();
                stage = Stage.TELEPORT;
                return null;
            }
            if (SafeTeleportRules.shouldEndFlight(chosen, flyingGameMode, current.getAbilities().flying)) {
                endFlight(current);
            }
            stage = Stage.TELEPORT;
            return null;
        }

        private ActionOutcome runTeleport(ActionContext context) throws Exception {
            ActionOutcome outcome = runCommand(context, SafeTeleportRules.teleportCommand(dimension, x, y, z, yaw, pitch));
            if (outcome == null) {
                return null;
            }
            if (!outcome.success()) {
                return result(false, "The teleport command failed: " + outcome.message(), context);
            }
            stage = Stage.ARRIVE;
            return null;
        }

        private ActionOutcome arrive(Minecraft minecraft, LocalPlayer current) {
            double distance = current.position().distanceTo(new Vec3(x, y, z));
            if (SafeTeleportRules.arrived(dimension, PlayerCompat.dimensionId(minecraft.level), distance)) {
                if (FLY.equals(chosen)) {
                    // a dimension change resets the client's flight
                    makeFly(current);
                }
                stage = Stage.SETTLE;
            }
            return null;
        }

        private ActionOutcome settleTick(ActionContext context, LocalPlayer current) {
            if (FLY.equals(chosen)) {
                makeFly(current);
            }
            if (++settleElapsed < settle) {
                return null;
            }
            return result(true, protectionRefused == null ? "Teleported"
                    : "Teleported without fall protection: the server refused Slow Falling", context);
        }

        private ActionOutcome runCommand(ActionContext context, String commandText) throws Exception {
            if (command == null) {
                command = CommunicationActions.command(commandText, COMMAND_FEEDBACK_TICKS, true).start(context);
            }
            ActionOutcome outcome = command.tick(context);
            if (outcome != null) {
                command = null;
            }
            return outcome;
        }

        private ActionOutcome result(boolean arrived, String message, ActionContext context) {
            Minecraft minecraft = context.minecraft();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("arrived", arrived);
            data.put("safety", chosen);
            if (protectionRefused != null) {
                data.put("slowFallingRefused", protectionRefused);
            }
            data.put("target", Map.of("x", x, "y", y, "z", z, "dimension", dimension == null ? "" : dimension.trim()));
            data.put("elapsedTicks", elapsed);
            LocalPlayer current = minecraft.player;
            if (current != null && minecraft.level != null) {
                Map<String, Object> safetyState = PlayerSafety.describe(context.platform(), minecraft.level, current);
                double fell = Math.max(0.0D, y - current.getY());
                double damage = Math.max(0.0D, healthBefore - current.getHealth());
                data.put("position", Map.of("x", current.getX(), "y", current.getY(), "z", current.getZ(),
                        "dimension", PlayerCompat.dimensionId(minecraft.level)));
                data.put("health", current.getHealth());
                data.putAll(safetyState);
                boolean leftFlying = current.getAbilities().flying
                        && !SafeTeleportRules.isFlyingGameMode(gameModeName(minecraft));
                List<String> warnings = new ArrayList<>();
                if (protectionRefused != null) {
                    warnings.add(SafeTeleportRules.slowFallingRefusedWarning(protectionRefused));
                }
                warnings.addAll(SafeTeleportRules.warnings(chosen, leftFlying, (Boolean) safetyState.get("overVoid"),
                        (Boolean) safetyState.get("floorKnown"), (Integer) safetyState.get("airBelow"), fell, damage));
                data.put("warnings", warnings);
            }
            data.put("incidents", IncidentTracker.CLIENT.since(incidentsBefore));
            boolean success = arrived && current != null && !current.isDeadOrDying();
            return new ActionOutcome(success, message, data);
        }
    }

    private static void makeFly(LocalPlayer player) {
        if (!player.getAbilities().flying) {
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        }
        player.resetFallDistance();
    }

    private static void endFlight(LocalPlayer player) {
        player.getAbilities().flying = false;
        player.onUpdateAbilities();
    }

    // the game mode controller, not the player-list entry behind Player#isCreative, which a server can leave out
    private static String gameModeName(Minecraft minecraft) {
        if (minecraft.gameMode == null) {
            throw new IllegalStateException("No client game mode is loaded");
        }
        return minecraft.gameMode.getPlayerMode().getName();
    }
}
