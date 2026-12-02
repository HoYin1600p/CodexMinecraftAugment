package com.hoyin1600p.cma.replay;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.player.LocalPlayer;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Factories for the {@code replay.*} actions. Reads run on the client thread inside the action tick. ReplayMod calls
 * that run nested client ticks or their own render loop (opening, jumping, leaving) are handed to Minecraft's task
 * queue, the same way ReplayMod's own GUI clicks reach them, and the action polls until they have finished.
 */
public final class ReplayActions {
    public static final int MAX_LIST_LIMIT = 256;
    public static final int MAX_TIMEOUT_SECONDS = 1800;

    private static final Pattern CAST_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    static final double MAX_CAMERA_COORDINATE = 30_000_000;
    private static volatile String openedName;

    private ReplayActions() {
    }

    public static ControlAction status(StalledTickPump pump) {
        return immediate("replay.status", "Report ReplayMod integration and playback status",
                context -> ActionOutcome.success("ReplayMod integration status",
                        statusSnapshot(ReplayModAdapter.get(), context.minecraft(), pump)));
    }

    public static ControlAction list(String filter, int offset, int limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit < 1 || limit > MAX_LIST_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIST_LIMIT);
        }
        return immediate("replay.list", "List replays in ReplayMod's replay folder", context -> {
            Map<String, Object> page = ReplayLibrary.list(requireAvailable().replayFolder(), filter, offset, limit);
            return ActionOutcome.success("Listed " + ((java.util.List<?>) page.get("replays")).size() + " of "
                    + page.get("total") + " replays", page);
        });
    }

    public static ControlAction open(String name, boolean ignoreModCompat, int timeoutSeconds) {
        ReplayLibrary.validateName(name);
        long timeoutNanos = timeoutNanos(timeoutSeconds);
        return action("replay.open", "Open replay " + name, ignored -> new ActionExecution() {
            private ScheduledCall<Boolean> call;
            private long deadline;

            @Override public void cancel(ControlContext context) {
                if (call != null) call.cancel();
            }

            @Override
            public ActionOutcome tick(ControlContext context) throws Exception {
                Minecraft minecraft = context.minecraft();
                ReplayModAdapter adapter = requireAvailable();
                if (call == null) {
                    if (adapter.replayActive()) {
                        return ActionOutcome.failure("a replay is already open; use replay.exit first");
                    }
                    if (minecraft.level != null) {
                        return ActionOutcome.failure("leave the current world before opening a replay");
                    }
                    Path file = ReplayLibrary.resolve(adapter.replayFolder(), name);
                    deadline = System.nanoTime() + timeoutNanos;
                    call = ScheduledCall.submit(minecraft, () -> adapter.startReplay(file, !ignoreModCompat));
                    return null;
                }
                if (!call.done()) {
                    return timedOut(deadline, "replay.open timed out while ReplayMod was opening the replay");
                }
                call.rethrow();
                if (!call.result()) {
                    return ActionOutcome.failure("ReplayMod showed its missing-mod warning for '" + name
                            + "'; retry with ignoreModCompat=true to open it anyway");
                }
                openedName = name;
                if (!adapter.replayActive() || !inWorld(minecraft)) {
                    return timedOut(deadline, "replay.open timed out waiting for the replay world to load");
                }
                return ActionOutcome.success("Opened replay " + name, statusSnapshot(adapter, minecraft, null));
            }
        });
    }

    public static ControlAction play(Double speed) {
        return immediate("replay.play", "Resume replay playback", context -> {
            ReplayModAdapter adapter = requireAsyncReplay();
            if (speed != null) {
                adapter.setSpeedSliderIndex(ReplaySpeeds.indexForSpeed(speed, adapter.playback().speedSliderSteps()));
            }
            adapter.play();
            return ActionOutcome.success("Replay playing", playbackSnapshot(adapter, context.minecraft()));
        });
    }

    public static ControlAction pause() {
        return immediate("replay.pause", "Pause replay playback", context -> {
            ReplayModAdapter adapter = requireAsyncReplay();
            adapter.pause();
            return ActionOutcome.success("Replay paused", playbackSnapshot(adapter, context.minecraft()));
        });
    }

    public static ControlAction speed(double speed) {
        return immediate("replay.speed", "Set the replay speed slider", context -> {
            ReplayModAdapter adapter = requireAsyncReplay();
            adapter.setSpeedSliderIndex(ReplaySpeeds.indexForSpeed(speed, adapter.playback().speedSliderSteps()));
            return ActionOutcome.success("Replay speed set to " + speed + "x",
                    playbackSnapshot(adapter, context.minecraft()));
        });
    }

    public static ControlAction jump(int timeMs, boolean retainCamera, int timeoutSeconds) {
        if (timeMs < 0) {
            throw new IllegalArgumentException("timeMs must not be negative");
        }
        long timeoutNanos = timeoutNanos(timeoutSeconds);
        return action("replay.jump", "Jump the replay to " + timeMs + " ms", ignored -> new ActionExecution() {
            private ScheduledCall<Void> call;
            private long deadline;
            private int fromMs;

            @Override public void cancel(ControlContext context) {
                if (call != null) call.cancel();
            }

            @Override
            public ActionOutcome tick(ControlContext context) {
                Minecraft minecraft = context.minecraft();
                if (call == null) {
                    ReplayModAdapter adapter = requireAsyncReplay();
                    ReplayModAdapter.Playback playback = adapter.playback();
                    if (playback.hurrying()) {
                        return ActionOutcome.failure("a replay jump is already in progress");
                    }
                    if (timeMs > playback.durationMs()) {
                        return ActionOutcome.failure("timeMs " + timeMs + " is past the replay duration of "
                                + playback.durationMs() + " ms");
                    }
                    fromMs = playback.timeMs();
                    deadline = System.nanoTime() + timeoutNanos;
                    call = ScheduledCall.submit(minecraft, () -> {
                        adapter.doJump(timeMs, retainCamera);
                        return null;
                    });
                    return null;
                }
                if (!call.done()) {
                    return timedOut(deadline, "replay.jump timed out while ReplayMod was jumping");
                }
                call.rethrow();
                ReplayModAdapter adapter = requireAvailable();
                if (!adapter.replayActive()) {
                    return ActionOutcome.failure("the replay closed during the jump");
                }
                if (adapter.playback().hurrying() || !inWorld(minecraft)) {
                    return timedOut(deadline, "replay.jump timed out waiting for the jump to finish");
                }
                Map<String, Object> data = playbackSnapshot(adapter, minecraft);
                data.put("fromMs", fromMs);
                data.put("targetMs", timeMs);
                data.put("restarted", timeMs < fromMs);
                return ActionOutcome.success("Jumped to " + data.get("timeMs") + " ms", data);
            }
        });
    }

    public static ControlAction exit(int timeoutSeconds) {
        long timeoutNanos = timeoutNanos(timeoutSeconds);
        return action("replay.exit", "Leave the open replay", ignored -> new ActionExecution() {
            private ScheduledCall<Void> call;
            private long deadline;

            @Override public void cancel(ControlContext context) {
                if (call != null) call.cancel();
            }

            @Override
            public ActionOutcome tick(ControlContext context) {
                Minecraft minecraft = context.minecraft();
                ReplayModAdapter adapter = requireAvailable();
                if (call == null) {
                    if (!adapter.replayActive()) {
                        return ActionOutcome.failure("no replay is open");
                    }
                    deadline = System.nanoTime() + timeoutNanos;
                    call = ScheduledCall.submit(minecraft, () -> {
                        adapter.endReplay();
                        return null;
                    });
                    return null;
                }
                if (!call.done()) {
                    return timedOut(deadline, "replay.exit timed out while ReplayMod was closing the replay");
                }
                call.rethrow();
                if (adapter.replayActive() || minecraft.level != null) {
                    return timedOut(deadline, "replay.exit timed out waiting for the replay world to unload");
                }
                openedName = null;
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("screen", screenName(minecraft));
                return ActionOutcome.success("Left the replay", data);
            }
        });
    }

    public static ControlAction camera() {
        return immediate("replay.camera.get", "Read the replay camera pose", context ->
                ActionOutcome.success("Read the replay camera", pose(requireOpenReplay().camera())));
    }

    public static ControlAction cameraSet(double x, double y, double z, Double yaw, Double pitch, Double roll) {
        for (double value : new double[]{x, y, z}) {
            if (!Double.isFinite(value) || Math.abs(value) > MAX_CAMERA_COORDINATE) {
                throw new IllegalArgumentException("x, y and z must be finite and within " + (long) MAX_CAMERA_COORDINATE);
            }
        }
        requireAngle(yaw, 360, "yaw");
        requireAngle(pitch, 90, "pitch");
        requireAngle(roll, 180, "roll");
        return immediate("replay.camera.set", "Move the replay camera", context -> {
            ReplayModAdapter adapter = requireOpenReplay();
            ReplayModAdapter.CameraPose current = adapter.camera();
            adapter.setCamera(new ReplayModAdapter.CameraPose(x, y, z,
                    yaw == null ? current.yaw() : yaw.floatValue(),
                    pitch == null ? current.pitch() : pitch.floatValue(),
                    roll == null ? current.roll() : roll.floatValue()));
            return ActionOutcome.success("Moved the replay camera", pose(adapter.camera()));
        });
    }

    private static void requireAngle(Double degrees, double limit, String field) {
        if (degrees != null && (!Double.isFinite(degrees) || Math.abs(degrees) > limit)) {
            throw new IllegalArgumentException(field + " must be between -" + (int) limit + " and " + (int) limit);
        }
    }

    private static Map<String, Object> pose(ReplayModAdapter.CameraPose pose) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("x", pose.x());
        data.put("y", pose.y());
        data.put("z", pose.z());
        data.put("yaw", pose.yaw());
        data.put("pitch", pose.pitch());
        data.put("roll", pose.roll());
        return data;
    }

    private static ReplayModAdapter requireOpenReplay() {
        ReplayModAdapter adapter = requireAvailable();
        if (!adapter.replayActive()) {
            throw new IllegalStateException("no replay is open");
        }
        return adapter;
    }

    public static ControlAction skins() {
        return immediate("replay.skins.list", "List the ReplayMod skin library", context -> {
            ReplayModAdapter adapter = requireAvailable();
            List<Map<String, Object>> skins = adapter.skins();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("folder", adapter.skinFolder().toString());
            data.put("skins", skins);
            return ActionOutcome.success("Listed " + skins.size() + " skins", data);
        });
    }

    public static ControlAction castGet() {
        return immediate("replay.cast.get", "Read the open replay's cast", context ->
                ActionOutcome.success("Read the replay cast", requireAvailable().castDescribe()));
    }

    public static ControlAction castSet(UUID uuid, String name, String skin, boolean nameTag) {
        requireCastName("name", name);
        if (skin != null) {
            requireCastName("skin", skin);
        }
        return immediate("replay.cast.set", "Cast " + uuid + " as " + name, context -> {
            Map<String, Object> member = requireAvailable().castSet(uuid, name, skin, nameTag);
            return ActionOutcome.success("Cast " + uuid + " as " + name
                    + (Boolean.TRUE.equals(member.get("nameChanged"))
                    ? "; the new name shows after a backward replay.jump or reopening the replay" : ""), member);
        });
    }

    public static ControlAction castRemove(UUID uuid) {
        return immediate("replay.cast.remove", "Remove " + uuid + " from the cast", context -> {
            boolean removed = requireAvailable().castRemove(uuid);
            return removed ? ActionOutcome.success("Removed " + uuid + " from the cast", Map.of("uuid", uuid.toString()))
                    : ActionOutcome.failure(uuid + " is not in the cast");
        });
    }

    private static void requireCastName(String field, String value) {
        if (value == null || !CAST_NAME.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " must be 1 to 16 letters, digits or underscores");
        }
    }

    static Map<String, Object> statusSnapshot(ReplayModAdapter adapter, Minecraft minecraft, StalledTickPump pump) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("available", adapter.available());
        if (!adapter.available()) {
            data.put("reason", adapter.unavailableReason());
            return data;
        }
        data.put("version", ReplayModAdapter.modVersion());
        boolean open = adapter.replayActive();
        data.put("replayOpen", open);
        if (pump != null) {
            data.put("stalledTickDispatch", pump.pumping());
        }
        if (!open) {
            openedName = null;
            data.put("screen", screenName(minecraft));
            return data;
        }
        data.put("name", openedName);
        data.putAll(playbackSnapshot(adapter, minecraft));
        return data;
    }

    static Map<String, Object> playbackSnapshot(ReplayModAdapter adapter, Minecraft minecraft) {
        ReplayModAdapter.Playback playback = adapter.playback();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("durationMs", playback.durationMs());
        data.put("timeMs", playback.timeMs());
        data.put("paused", playback.paused());
        data.put("speed", playback.paused() && playback.speedSliderSteps() > 0
                ? ReplaySpeeds.speedForIndex(playback.speedSliderIndex()) : playback.speed());
        data.put("asyncMode", playback.asyncMode());
        data.put("hurrying", playback.hurrying());
        data.put("quickMode", playback.quickMode());
        data.put("cameraView", playback.cameraView());
        data.put("spectatedUuid", playback.spectatedUuid() == null ? null : playback.spectatedUuid().toString());
        LocalPlayer camera = minecraft.player;
        if (camera != null) {
            Map<String, Object> pose = new LinkedHashMap<>();
            pose.put("x", camera.getX());
            pose.put("y", camera.getY());
            pose.put("z", camera.getZ());
            pose.put("yaw", camera.getYRot());
            pose.put("pitch", camera.getXRot());
            data.put("camera", pose);
        }
        data.put("screen", screenName(minecraft));
        return data;
    }

    private static boolean inWorld(Minecraft minecraft) {
        return minecraft.level != null && minecraft.player != null
                && !(minecraft.screen instanceof ReceivingLevelScreen);
    }

    private static String screenName(Minecraft minecraft) {
        return minecraft.screen == null ? null : minecraft.screen.getClass().getName();
    }

    private static ReplayModAdapter requireAvailable() {
        ReplayModAdapter adapter = ReplayModAdapter.get();
        if (!adapter.available()) {
            throw new IllegalStateException("ReplayMod integration unavailable: " + adapter.unavailableReason());
        }
        return adapter;
    }

    private static ReplayModAdapter requireAsyncReplay() {
        ReplayModAdapter adapter = requireAvailable();
        if (!adapter.replayActive()) {
            throw new IllegalStateException("no replay is open");
        }
        if (!adapter.playback().asyncMode()) {
            throw new IllegalStateException("the replay is in path playback or rendering; playback control is locked");
        }
        return adapter;
    }

    private static long timeoutNanos(int timeoutSeconds) {
        if (timeoutSeconds < 1 || timeoutSeconds > MAX_TIMEOUT_SECONDS) {
            throw new IllegalArgumentException("timeoutSeconds must be between 1 and " + MAX_TIMEOUT_SECONDS);
        }
        return TimeUnit.SECONDS.toNanos(timeoutSeconds);
    }

    private static ActionOutcome timedOut(long deadline, String message) {
        return System.nanoTime() > deadline ? ActionOutcome.failure(message) : null;
    }

    @FunctionalInterface
    private interface Immediate {
        ActionOutcome run(ControlContext context) throws Exception;
    }

    private static ControlAction immediate(String type, String describe, Immediate operation) {
        return action(type, describe, ignored -> operation::run);
    }

    @FunctionalInterface
    private interface Starter {
        ActionExecution start(ControlContext context);
    }

    private static ControlAction action(String type, String describe, Starter starter) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return describe;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                ActionExecution execution = starter.start(context);
                return new ActionExecution() {
                    @Override public ActionOutcome tick(ControlContext tickContext) throws Exception {
                        return guarded(() -> execution.tick(tickContext));
                    }

                    @Override public void cancel(ControlContext tickContext) {
                        execution.cancel(tickContext);
                    }

                    @Override public ActionOutcome cancellationTick(ControlContext tickContext) throws Exception {
                        return guarded(() -> execution.cancellationTick(tickContext));
                    }
                };
            }
        };
    }

    @FunctionalInterface
    private interface Guarded {
        ActionOutcome run() throws Exception;
    }

    static ActionOutcome guarded(Guarded body) throws Exception {
        try {
            return body.run();
        } catch (IllegalStateException | IllegalArgumentException exception) {
            return ActionOutcome.failure(exception.getMessage() == null
                    ? exception.getClass().getSimpleName() : exception.getMessage());
        } catch (LinkageError error) {
            return ActionOutcome.failure("Installed ReplayMod is incompatible with this CMA adapter: "
                    + error.getClass().getSimpleName());
        }
    }
}
