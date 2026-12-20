package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.mixin.MouseHandlerInvoker;
import com.hoyin1600p.cma.state.ClientStateService;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.time.Instant;
import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CompletableFuture;

public final class MinecraftActions {
    private MinecraftActions() {
    }

    public static ControlAction displayMessage(String message) {
        return immediate("message", "Display a client-side message", context -> {
            LocalPlayer player = requirePlayer(context.minecraft());
            player.displayClientMessage(new TextComponent(message), false);
            return ActionOutcome.success("Displayed client message");
        });
    }

    public static ControlAction sendChat(String message) {
        return immediate("chat", "Send chat: " + message, context -> {
            LocalPlayer player = requirePlayer(context.minecraft());
            if (message == null || message.isBlank()) {
                return ActionOutcome.failure("Chat message cannot be blank");
            }
            player.chat(message);
            return ActionOutcome.success("Sent chat message");
        });
    }

    public static ControlAction runCommand(String command) {
        return runCommand(command, 20, false);
    }

    public static ControlAction runCommand(String command, int feedbackTicks, boolean allowUnverified) {
        String normalized = normalizeCommand(command);
        int boundedFeedbackTicks = Math.max(1, Math.min(100, feedbackTicks));
        return new DescribedAction("command", "Run command with acknowledgement: " + normalized) {
            @Override
            public ActionExecution start(ControlContext context) {
                requirePlayer(context.minecraft());
                ClientStateService state = CodexMinecraftAugment.clientState();
                boolean paced = context.minecraft().getSingleplayerServer() == null;

                return new ActionExecution() {
                    private final List<ClientStateService.ChatRecord> feedback = new ArrayList<>();
                    private CommandDispatch.Result dispatch;
                    private boolean clientHandled;
                    private long cursor;
                    private int elapsedTicks;

                    {
                        dispatchWhenPaced(context);
                    }

                    private boolean dispatchWhenPaced(ControlContext dispatchContext) {
                        if (paced && !ServerCommandPacing.ready(System.nanoTime())) {
                            return false;
                        }
                        cursor = state.latestChatSequence();
                        dispatch = CommandDispatch.dispatch(requirePlayer(dispatchContext.minecraft()), normalized);
                        clientHandled = dispatch.clientHandled();
                        return true;
                    }

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        if (dispatch == null && !dispatchWhenPaced(tickContext)) {
                            return null;
                        }
                        elapsedTicks++;
                        if (dispatch.clientError() != null) {
                            return new ActionOutcome(false, "Minecraft rejected the command: " + dispatch.clientError(),
                                    commandResult(normalized, true, false, "rejected", elapsedTicks, feedback));
                        }
                        ClientStateService.ChatBatch batch = state.chatAfter(cursor, 100);
                        cursor = batch.nextSequence();
                        feedback.addAll(batch.messages());
                        for (ClientStateService.ChatRecord record : batch.messages()) {
                            if (ClientStateService.isCommandRejection(record)) {
                                return new ActionOutcome(false, "Minecraft rejected the command: " + record.text(),
                                        commandResult(normalized, clientHandled, false, "rejected", elapsedTicks, feedback));
                            }
                        }

                        if (clientHandled && elapsedTicks >= 1) {
                            return ActionOutcome.success("Executed acknowledged client command",
                                    commandResult(normalized, true, true, "client_handled", elapsedTicks, feedback));
                        }
                        boolean acknowledged = feedback.stream().anyMatch(ClientStateService.ChatRecord::systemMessage);
                        if (acknowledged) {
                            return ActionOutcome.success("Minecraft acknowledged the server command",
                                    commandResult(normalized, false, true, "server_feedback", elapsedTicks, feedback));
                        }
                        if (elapsedTicks < boundedFeedbackTicks) {
                            return null;
                        }
                        if (allowUnverified) {
                            return ActionOutcome.success("Command dispatched without Minecraft acknowledgement",
                                    commandResult(normalized, false, false, "unverified_dispatch", elapsedTicks, feedback));
                        }
                        return new ActionOutcome(false, "Command was dispatched but Minecraft did not acknowledge it",
                                commandResult(normalized, false, false, "unacknowledged", elapsedTicks, feedback));
                    }
                };
            }
        };
    }

    public static ControlAction setView(float yaw, float pitch) {
        float boundedPitch = Math.max(-90.0F, Math.min(90.0F, pitch));
        return immediate("look", String.format(Locale.ROOT, "Set view to %.3f %.3f", yaw, boundedPitch), context -> {
            LocalPlayer player = requirePlayer(context.minecraft());
            setPose(player, player.getX(), player.getY(), player.getZ(), yaw, boundedPitch);
            return ActionOutcome.success("Updated player view", Map.of("yaw", yaw, "pitch", boundedPitch));
        });
    }

    public static ControlAction teleport(double x, double y, double z, float yaw, float pitch) {
        String command = String.format(Locale.ROOT, "/tp @s %.6f %.6f %.6f %.3f %.3f", x, y, z, yaw, pitch);
        ControlAction delegate = runCommand(command);
        return new ControlAction() {
            @Override
            public String type() {
                return "teleport";
            }

            @Override
            public String describe() {
                return delegate.describe();
            }

            @Override
            public ActionExecution start(ControlContext context) throws Exception {
                return delegate.start(context);
            }
        };
    }

    public static ControlAction setKey(String translationKey, boolean down) {
        return immediate(down ? "key.press" : "key.release", (down ? "Press " : "Release ") + translationKey, context -> {
            KeyMapping mapping = requireKey(context.inputs(), translationKey);
            String blocked = down ? GameplayKeyGuard.blockedReason(context.minecraft()) : "";
            if (!blocked.isEmpty()) {
                return ActionOutcome.failure(blocked);
            }
            context.inputs().set(mapping, down);
            if (down) {
                // A physical press also clicks the mapping once; mods that read consumeClick() depend on it.
                context.inputs().click(mapping);
            }
            context.inputs().fireKeyInput(mapping, down ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE);
            return ActionOutcome.success(
                    down ? "Pressed key binding" : "Released key binding",
                    Map.of("key", mapping.getName(), "down", down)
            );
        });
    }

    public static ControlAction tapKey(String translationKey, int holdTicks) {
        int duration = Math.max(1, holdTicks);
        return new DescribedAction("key.tap", "Tap " + translationKey + " for " + duration + " tick(s)") {
            @Override
            public ActionExecution start(ControlContext context) {
                if (BackgroundInput.isolated() && duration > 40) throw new IllegalArgumentException("Background key hold exceeds 40 ticks");
                KeyMapping mapping = requireKey(context.inputs(), translationKey);
                String blocked = GameplayKeyGuard.blockedReason(context.minecraft());
                if (!blocked.isEmpty()) {
                    return ignored -> ActionOutcome.failure(blocked);
                }
                return new ActionExecution() {
                    private final long deadline = System.nanoTime() + 2_000_000_000L;
                    private int elapsed;
                    private boolean started;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        if (!started) {
                            started = true;
                            tickContext.inputs().set(mapping, true);
                            tickContext.inputs().click(mapping);
                            tickContext.inputs().fireKeyInput(mapping, GLFW.GLFW_PRESS);
                        }
                        elapsed++;
                        if (elapsed < duration && (!BackgroundInput.isolated() || System.nanoTime() < deadline)) {
                            return null;
                        }
                        release(tickContext);
                        return ActionOutcome.success(
                                "Tapped key binding",
                                Map.of("key", mapping.getName(), "holdTicks", duration)
                        );
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        if (started) {
                            release(cancelContext);
                        }
                    }

                    private void release(ControlContext releaseContext) {
                        releaseContext.inputs().set(mapping, false);
                        releaseContext.inputs().fireKeyInput(mapping, GLFW.GLFW_RELEASE);
                    }
                };
            }
        };
    }

    public static ControlAction releaseInputs() {
        return immediate("key.release_all", "Release every CMA-controlled input", context -> {
            int released = context.inputs().releaseAll();
            return ActionOutcome.success("Released CMA-controlled inputs", Map.of("released", released));
        });
    }

    public static ControlAction applyInput(
            Map<String, Boolean> keyStates,
            Float yaw,
            Float pitch,
            Integer hotbarSlot,
            boolean releaseUnspecified
    ) {
        Map<String, Boolean> requestedKeys = Collections.unmodifiableMap(new LinkedHashMap<>(keyStates));
        return immediate("input.apply", "Atomically apply input, view, and hotbar state", context -> {
            List<Map.Entry<KeyMapping, Boolean>> resolvedKeys = requestedKeys.entrySet().stream()
                    .map(entry -> Map.entry(requireKey(context.inputs(), entry.getKey()), entry.getValue()))
                    .toList();
            LocalPlayer player = yaw == null && pitch == null && hotbarSlot == null
                    ? context.minecraft().player
                    : requirePlayer(context.minecraft());
            if (hotbarSlot != null && (hotbarSlot < 0 || hotbarSlot > 8)) {
                return ActionOutcome.failure("Hotbar slot must be between 0 and 8");
            }

            int released = releaseUnspecified ? context.inputs().releaseAll() : 0;
            for (Map.Entry<KeyMapping, Boolean> entry : resolvedKeys) {
                context.inputs().set(entry.getKey(), entry.getValue());
            }
            if (player != null && (yaw != null || pitch != null)) {
                float finalYaw = yaw == null ? player.getYRot() : yaw;
                float finalPitch = Math.max(-90.0F, Math.min(90.0F, pitch == null ? player.getXRot() : pitch));
                setPose(player, player.getX(), player.getY(), player.getZ(), finalYaw, finalPitch);
            }
            if (player != null && hotbarSlot != null) {
                player.getInventory().selected = hotbarSlot;
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("keys", requestedKeys);
            result.put("releasedBeforeApply", released);
            result.put("controlledKeys", context.inputs().controlledKeys());
            if (player != null) {
                result.put("yaw", player.getYRot());
                result.put("pitch", player.getXRot());
                result.put("hotbarSlot", player.getInventory().selected);
            }
            return ActionOutcome.success("Applied atomic client control state", result);
        });
    }

    public static ControlAction clickScreen(double guiX, double guiY, int button) {
        return clickScreen(guiX, guiY, button, 0);
    }

    public static ControlAction clickScreen(double guiX, double guiY, int button, int modifiers) {
        return immediate("ui.click", String.format(Locale.ROOT, "Click screen at %.2f %.2f with button %d", guiX, guiY, button), context -> {
            Screen screen = requireScreen(context.minecraft());
            boolean[] handled = SyntheticScreenModifiers.withModifiers(modifiers, () -> {
                boolean pressed = ScreenInputDispatcher.click(screen, guiX, guiY, button, true);
                Screen target = ScreenInputDispatcher.releaseTarget(context.minecraft(), screen);
                boolean released = target != null && ScreenInputDispatcher.click(target, guiX, guiY, button, false);
                return new boolean[]{pressed, released};
            });
            return ActionOutcome.success("Dispatched screen click", Map.of(
                    "x", guiX,
                    "y", guiY,
                    "button", button,
                    "modifiers", modifiers,
                    "pressedHandled", handled[0],
                    "releasedHandled", handled[1],
                    "screen", screen.getClass().getName()
            ));
        });
    }

    public static ControlAction scrollScreen(double guiX, double guiY, double amount) {
        return scrollScreen(guiX, guiY, amount, 0);
    }

    public static ControlAction scrollScreen(double guiX, double guiY, double amount, int modifiers) {
        return immediate("ui.scroll", String.format(Locale.ROOT, "Scroll screen at %.2f %.2f by %.2f", guiX, guiY, amount), context -> {
            Screen screen = requireScreen(context.minecraft());
            boolean handled = SyntheticScreenModifiers.withModifiers(modifiers,
                    () -> ScreenInputDispatcher.scroll(screen, guiX, guiY, amount));
            return ActionOutcome.success("Dispatched screen scroll", Map.of(
                    "x", guiX,
                    "y", guiY,
                    "amount", amount,
                    "modifiers", modifiers,
                    "handled", handled,
                    "screen", screen.getClass().getName()
            ));
        });
    }

    public static ControlAction scrollMouse(double vertical, double horizontal) {
        return immediate("mouse.scroll", String.format(
                Locale.ROOT,
                "Dispatch mouse wheel vertical %.3f horizontal %.3f",
                vertical,
                horizontal
        ), context -> {
            Minecraft minecraft = context.minecraft();
            int hotbarBefore = minecraft.player == null ? -1 : minecraft.player.getInventory().selected;
            String screen = minecraft.screen == null ? "none" : minecraft.screen.getClass().getName();
            ((MouseHandlerInvoker) minecraft.mouseHandler).cma$invokeScroll(
                    minecraft.getWindow().getWindow(),
                    horizontal,
                    vertical
            );
            int hotbarAfter = minecraft.player == null ? -1 : minecraft.player.getInventory().selected;
            return ActionOutcome.success("Dispatched normal Minecraft mouse wheel input", Map.of(
                    "vertical", vertical,
                    "horizontal", horizontal,
                    "screen", screen,
                    "hotbarBefore", hotbarBefore,
                    "hotbarAfter", hotbarAfter,
                    "discreteScroll", minecraft.options.discreteMouseScroll,
                    "sensitivity", minecraft.options.mouseWheelSensitivity
            ));
        });
    }

    public static ControlAction pressScreenKey(int keyCode, int scanCode, int modifiers) {
        return immediate("ui.key", "Dispatch screen key " + keyCode, context -> {
            if (BackgroundInput.isolated() && (modifiers & 2)!=0 && (keyCode==67 || keyCode==86 || keyCode==88)) throw new IllegalArgumentException("Clipboard shortcuts are unavailable in background mode; use ui.replace_text, or clipboard.set before a paste button");
            Screen screen = requireScreen(context.minecraft());
            boolean handled = SyntheticScreenModifiers.withModifiers(modifiers, () -> {
                boolean pressed = ScreenInputDispatcher.key(screen, keyCode, scanCode, modifiers, true);
                Screen target = ScreenInputDispatcher.releaseTarget(context.minecraft(), screen);
                if (target != null) ScreenInputDispatcher.key(target, keyCode, scanCode, modifiers, false);
                return pressed;
            });
            return ActionOutcome.success("Dispatched screen key", Map.of(
                    "keyCode", keyCode,
                    "scanCode", scanCode,
                    "modifiers", modifiers,
                    "handled", handled,
                    "screen", screen.getClass().getName()
            ));
        });
    }

    public static ControlAction typeScreenText(String text) {
        return immediate("ui.type", "Type text into the current screen", context -> {
            if (text.length()>4096) throw new IllegalArgumentException("Text exceeds 4096 characters");
            Screen screen = requireScreen(context.minecraft());
            int handled = 0;
            for (int index = 0; index < text.length(); index++) {
                if (context.minecraft().screen != screen) break;
                if (ScreenInputDispatcher.character(screen, text.charAt(index))) {
                    handled++;
                }
            }
            return ActionOutcome.success("Dispatched screen text", Map.of(
                    "characters", text.length(),
                    "handledCharacters", handled,
                    "screen", screen.getClass().getName()
            ));
        });
    }

    public static ControlAction waitTicks(int ticks) {
        int duration = Math.max(0, ticks);
        return new DescribedAction("wait", "Wait " + duration + " client tick(s)") {
            @Override
            public ActionExecution start(ControlContext context) {
                return new ActionExecution() {
                    private int elapsed;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        if (elapsed++ < duration) {
                            return null;
                        }
                        return ActionOutcome.success("Wait completed", Map.of("ticks", duration));
                    }
                };
            }
        };
    }

    public static ControlAction moveTo(double x, double y, double z, float yaw, float pitch, double blocksPerSecond) {
        double speed = Math.max(0.1D, blocksPerSecond);
        return new DescribedAction(
                "move",
                String.format(Locale.ROOT, "Move to %.3f %.3f %.3f at %.3f blocks/s", x, y, z, speed)
        ) {
            @Override
            public ActionExecution start(ControlContext context) {
                LocalPlayer starting = requirePlayer(context.minecraft());
                Vec3 target = new Vec3(x, y, z);
                String startDimension = starting.level.dimension().location().toString();
                MoveProgress progress = new MoveProgress(starting.position().distanceTo(target), speed / 20.0D);
                return new ActionExecution() {
                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        Minecraft minecraft = tickContext.minecraft();
                        LocalPlayer player = minecraft.player;
                        String dimension = player == null ? "" : player.level.dimension().location().toString();
                        double remaining = player == null ? Double.NaN : player.position().distanceTo(target);
                        MoveProgress.Stop stop = progress.check(player != null, player != null && player.isDeadOrDying(),
                                startDimension, dimension, remaining);
                        if (stop != null) {
                            Map<String, Object> data = new LinkedHashMap<>();
                            data.put("reason", stop.reason());
                            data.put("startDimension", startDimension);
                            data.put("dimension", dimension);
                            if (player != null) {
                                data.put("position", Map.of("x", player.getX(), "y", player.getY(), "z", player.getZ()));
                                data.put("remainingBlocks", remaining);
                            }
                            data.put("elapsedTicks", progress.elapsedTicks());
                            return new ActionOutcome(false, stop.message(), data);
                        }
                        Vec3 current = player.position();
                        Vec3 delta = target.subtract(current);
                        double distance = delta.length();
                        double step = speed / 20.0D;
                        if (distance <= step) {
                            setPose(player, x, y, z, yaw, pitch);
                            return ActionOutcome.success("Reached movement target", Map.of(
                                    "x", x, "y", y, "z", z,
                                    "yaw", yaw, "pitch", pitch,
                                    "blocksPerSecond", speed
                            ));
                        }
                        Vec3 next = current.add(delta.normalize().scale(step));
                        setPose(player, next.x, next.y, next.z, yaw, pitch);
                        return null;
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        LocalPlayer player = cancelContext.minecraft().player;
                        if (player != null) {
                            player.setDeltaMovement(Vec3.ZERO);
                        }
                    }
                };
            }
        };
    }

    public static ControlAction screenshot(String requestedName) {
        String filename = sanitizeScreenshotName(requestedName);
        return new DescribedAction("screenshot", "Capture screenshot " + filename) {
            @Override
            public ActionExecution start(ControlContext context) {
                Minecraft minecraft = context.minecraft();
                AtomicReference<ActionOutcome> outcome = new AtomicReference<>();
                java.nio.file.Path runtime = com.hoyin1600p.cma.runtime.CmaRuntimePaths.currentInstance();
                Screenshot.grab(
                        runtime.toFile(),
                        filename,
                        minecraft.getMainRenderTarget(),
                        component -> outcome.set(new ActionOutcome(
                                java.nio.file.Files.isRegularFile(runtime.resolve("screenshots").resolve(filename)),
                                component.getString(), Map.of("filename", filename, "category", "screenshots")))
                );
                return tickContext -> outcome.get();
            }
        };
    }

    public static ControlAction setFullscreen(boolean enabled) {
        return immediate("client.fullscreen", "Set fullscreen enabled=" + enabled, context -> {
            boolean before = context.minecraft().getWindow().isFullscreen();
            if (before != enabled) {
                context.minecraft().getWindow().toggleFullScreen();
            }
            return ActionOutcome.success("Updated fullscreen state", Map.of(
                    "before", before,
                    "fullscreen", context.minecraft().getWindow().isFullscreen()
            ));
        });
    }

    public static ControlAction resizeWindow(int width, int height) {
        int boundedWidth = Math.max(320, Math.min(width, 16384));
        int boundedHeight = Math.max(240, Math.min(height, 16384));
        return immediate("client.resize", "Resize window to " + boundedWidth + "x" + boundedHeight, context -> {
            if (context.minecraft().getWindow().isFullscreen()) {
                return ActionOutcome.failure("Window resize requires windowed mode");
            }
            GLFW.glfwSetWindowSize(context.minecraft().getWindow().getWindow(), boundedWidth, boundedHeight);
            return ActionOutcome.success("Requested window resize", Map.of(
                    "width", boundedWidth,
                    "height", boundedHeight
            ));
        });
    }

    public static ControlAction setHudHidden(boolean hidden) {
        return immediate("client.hud", "Set HUD hidden=" + hidden, context -> {
            boolean before = context.minecraft().options.hideGui;
            context.minecraft().options.hideGui = hidden;
            return ActionOutcome.success("Updated HUD visibility", Map.of("before", before, "hidden", hidden));
        });
    }

    public static ControlAction setRenderDistance(int chunks) {
        int bounded = Math.max(2, Math.min(chunks, 64));
        return immediate("client.render_distance", "Set vanilla render distance to " + bounded, context -> {
            int before = context.minecraft().options.renderDistance;
            context.minecraft().options.renderDistance = bounded;
            context.minecraft().options.save();
            context.minecraft().levelRenderer.allChanged();
            return ActionOutcome.success("Updated vanilla render distance", Map.of(
                    "before", before,
                    "renderDistance", bounded
            ));
        });
    }

    public static ControlAction setGuiScale(int scale) {
        return immediate("client.gui_scale", "Set GUI scale to " + (scale == GuiScaleRules.AUTO ? "Auto" : scale), context -> {
            Minecraft minecraft = context.minecraft();
            Window window = minecraft.getWindow();
            int maximumScale = window.calculateScale(GuiScaleRules.AUTO, minecraft.isEnforceUnicode());
            Optional<String> rejection = GuiScaleRules.rejection(scale, maximumScale, window.getWidth(), window.getHeight());
            if (rejection.isPresent()) {
                return new ActionOutcome(false, rejection.get(), Map.of(
                        "requestedScale", scale, "maxScale", maximumScale, "viewport", guiViewport(window)));
            }
            int before = minecraft.options.guiScale;
            minecraft.options.guiScale = scale;
            minecraft.resizeDisplay();
            minecraft.options.save();
            return ActionOutcome.success("Updated GUI scale", Map.of(
                    "before", before,
                    "scale", minecraft.options.guiScale,
                    "maxScale", maximumScale,
                    "viewport", guiViewport(window)
            ));
        });
    }

    private static Map<String, Object> guiViewport(Window window) {
        return GuiScaleRules.viewport(window.getWidth(), window.getHeight(),
                window.getGuiScaledWidth(), window.getGuiScaledHeight(), window.getGuiScale());
    }

    public static ControlAction setVideoSettings(boolean vsync, int frameLimit) {
        int boundedLimit = Math.max(10, Math.min(frameLimit, 260));
        return immediate("client.video_settings", "Set deterministic video limits", context -> {
            Minecraft minecraft = context.minecraft();
            boolean beforeVsync = minecraft.options.enableVsync;
            int beforeLimit = minecraft.options.framerateLimit;
            minecraft.options.enableVsync = vsync;
            minecraft.options.framerateLimit = boundedLimit;
            minecraft.getWindow().updateVsync(vsync);
            minecraft.options.save();
            return ActionOutcome.success("Updated deterministic video settings", Map.of(
                    "beforeVsync", beforeVsync,
                    "beforeFrameLimit", beforeLimit,
                    "vsync", vsync,
                    "frameLimit", boundedLimit
            ));
        });
    }

    public static ControlAction reloadResources() {
        return new DescribedAction("client.reload_resources", "Reload resource packs") {
            @Override
            public ActionExecution start(ControlContext context) {
                CompletableFuture<Void> reload = context.minecraft().reloadResourcePacks();
                return tickContext -> {
                    if (!reload.isDone()) {
                        return null;
                    }
                    if (reload.isCompletedExceptionally()) {
                        return ActionOutcome.failure("Resource reload failed");
                    }
                    return ActionOutcome.success("Resource reload completed");
                };
            }
        };
    }

    public static ControlAction disconnect() {
        return new DescribedAction("client.disconnect", "Gracefully leave the current world") {
            @Override
            public ActionExecution start(ControlContext context) {
                CodexMinecraftAugment.control().requireStandaloneClientLifecycle();
                Minecraft minecraft = context.minecraft();
                if (minecraft.level == null) {
                    return ignored -> ActionOutcome.success("No client world is loaded");
                }
                boolean localWorld = minecraft.hasSingleplayerServer();
                CodexMinecraftAugment.control().runClientLogout(() -> {
                    minecraft.level.disconnect();
                    if (localWorld) {
                        minecraft.clearLevel(new GenericDirtMessageScreen(new TranslatableComponent("menu.savingLevel")));
                    } else {
                        minecraft.clearLevel();
                    }
                    minecraft.setScreen(new TitleScreen());
                });
                return new ActionExecution() {
                    private int elapsedTicks;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        elapsedTicks++;
                        Minecraft current = tickContext.minecraft();
                        if (current.level == null && current.player == null
                                && current.screen instanceof TitleScreen) {
                            return ActionOutcome.success("Disconnected cleanly", Map.of(
                                    "localWorld", localWorld,
                                    "elapsedTicks", elapsedTicks
                            ));
                        }
                        if (elapsedTicks >= 1200) {
                            return ActionOutcome.failure("Timed out waiting for a clean disconnect");
                        }
                        return null;
                    }
                };
            }
        };
    }

    public static ControlAction quit() {
        return new DescribedAction("client.quit", "Save and disconnect, then request normal client shutdown") {
            @Override
            public ActionExecution start(ControlContext context) throws Exception {
                ActionExecution leaving = disconnect().start(context);
                return new ActionExecution() {
                    @Override
                    public ActionOutcome tick(ControlContext current) throws Exception {
                        ActionOutcome outcome = leaving.tick(current);
                        if (outcome == null || !outcome.success()) return outcome;
                        if (current.minecraft().getSingleplayerServer() != null) return null;
                        if (CodexMinecraftAugment.control().resetPending()) return null;
                        ClientShutdown.schedule();
                        return ActionOutcome.success("World disconnected; normal client shutdown scheduled", Map.of(
                                "shutdownRequested", true, "processExitVerified", false,
                                "acknowledgementWindowMilliseconds", 2000));
                    }

                    @Override
                    public void cancel(ControlContext current) {
                        leaving.cancel(current);
                        ClientShutdown.cancel();
                    }
                };
            }
        };
    }

    public static ControlAction profileStart() {
        return immediate("profile.start", "Start Spark client profile", context -> {
            CodexMinecraftAugment.sparkMonitor().begin("manual");
            return executeCommand(context, normalizeCommand(CmaConfig.SPARK_START_COMMAND.get()));
        });
    }

    public static ControlAction profileStop() {
        return immediate("profile.stop", "Stop Spark client profile", context -> {
            ActionOutcome outcome = executeCommand(context, normalizeCommand(CmaConfig.SPARK_STOP_COMMAND.get()));
            CodexMinecraftAugment.sparkMonitor().stopped();
            return outcome;
        });
    }

    public static ControlAction profileTimed(String requestedName, int durationTicks) {
        String name = requestedName == null || requestedName.isBlank() ? "timed" : requestedName.trim();
        if (!name.matches("[A-Za-z0-9._-]{1,80}")) {
            throw new IllegalArgumentException("Spark session name must use 1-80 letters, numbers, dots, dashes, or underscores");
        }
        int duration = Math.max(20, Math.min(durationTicks, 144000));
        return new DescribedAction("profile.timed", "Run Spark profile " + name + " for " + duration + " ticks") {
            @Override
            public ActionExecution start(ControlContext context) {
                return new ActionExecution() {
                    private int elapsed;
                    private int reportWait;
                    private boolean started;
                    private boolean stopped;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        if (!started) {
                            CodexMinecraftAugment.diagnostics().marker("Spark session " + name + " starting");
                            CodexMinecraftAugment.sparkMonitor().begin(name);
                            executeCommand(tickContext, normalizeCommand(CmaConfig.SPARK_START_COMMAND.get()));
                            started = true;
                            return null;
                        }
                        if (!stopped && elapsed++ >= duration) {
                            executeCommand(tickContext, normalizeCommand(CmaConfig.SPARK_STOP_COMMAND.get()));
                            CodexMinecraftAugment.sparkMonitor().stopped();
                            CodexMinecraftAugment.diagnostics().marker("Spark session " + name + " stopped");
                            stopped = true;
                            return null;
                        }
                        if (!stopped) {
                            return null;
                        }
                        Optional<SparkMonitor.Report> report = CodexMinecraftAugment.sparkMonitor().lastReport();
                        if (report.isPresent()) {
                            SparkMonitor.Report value = report.get();
                            return ActionOutcome.success("Completed timed Spark profile", Map.of(
                                    "name", name,
                                    "durationTicks", duration,
                                    "viewerUrl", value.viewerUrl(),
                                    "rawDataUrl", value.rawDataUrl(),
                                    "capturedAt", value.capturedAt().toString()
                            ));
                        }
                        if (reportWait++ >= CmaConfig.SPARK_REPORT_TIMEOUT_TICKS.get()) {
                            return ActionOutcome.failure("Spark stopped but no report URL was captured before the timeout");
                        }
                        return null;
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        if (started && !stopped) {
                            executeCommand(cancelContext, normalizeCommand(CmaConfig.SPARK_STOP_COMMAND.get()));
                            CodexMinecraftAugment.sparkMonitor().stopped();
                        }
                    }
                };
            }
        };
    }

    public static ControlAction profileReport() {
        return immediate("profile.report", "Read the last captured Spark report", context ->
                CodexMinecraftAugment.sparkMonitor().lastReport()
                        .map(report -> ActionOutcome.success("Captured Spark report", Map.of(
                                "viewerUrl", report.viewerUrl(),
                                "key", report.key(),
                                "rawDataUrl", report.rawDataUrl(),
                                "capturedAt", report.capturedAt().toString()
                        )))
                        .orElseGet(() -> ActionOutcome.failure("No Spark report URL has been captured")));
    }

    public static ControlAction debugSnapshot() {
        return immediate("debug.snapshot", "Capture client debug state", context -> {
            Minecraft minecraft = context.minecraft();
            Runtime runtime = Runtime.getRuntime();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("capturedAt", Instant.now().toString());
            FrameMonitor.Snapshot frame = CodexMinecraftAugment.frameMonitor().snapshot();
            data.put("fps", frame.framesPerSecond());
            data.put("lastFrameMilliseconds", frame.lastFrameMilliseconds());
            data.put("worstFrameMilliseconds", frame.worstFrameMilliseconds());
            data.put("memoryUsedBytes", runtime.totalMemory() - runtime.freeMemory());
            data.put("memoryCommittedBytes", runtime.totalMemory());
            data.put("memoryMaxBytes", runtime.maxMemory());
            data.put("availableProcessors", runtime.availableProcessors());
            data.put("renderDistance", minecraft.options.renderDistance);
            data.put("windowWidth", minecraft.getWindow().getScreenWidth());
            data.put("windowHeight", minecraft.getWindow().getScreenHeight());
            data.put("screen", minecraft.screen == null ? "none" : minecraft.screen.getClass().getName());
            data.put("controlledKeys", context.inputs().controlledKeys());

            ClientLevel level = minecraft.level;
            if (level != null) {
                data.put("dimension", level.dimension().location().toString());
                data.put("loadedChunks", level.getChunkSource().getLoadedChunksCount());
                data.put("renderedChunks", minecraft.levelRenderer.countRenderedChunks());
                int entityCount = 0;
                for (Entity ignored : level.entitiesForRendering()) {
                    entityCount++;
                }
                data.put("entitiesForRendering", entityCount);
            }

            LocalPlayer player = minecraft.player;
            if (player != null) {
                data.put("x", player.getX());
                data.put("y", player.getY());
                data.put("z", player.getZ());
                data.put("yaw", player.getYRot());
                data.put("pitch", player.getXRot());
                data.put("gameMode", minecraft.gameMode == null ? "unknown" : minecraft.gameMode.getPlayerMode().getName());
            }
            return ActionOutcome.success("Captured client debug state", data);
        });
    }

    private static ControlAction immediate(String type, String description, ImmediateOperation operation) {
        return new DescribedAction(type, description) {
            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    private static LocalPlayer requirePlayer(Minecraft minecraft) {
        if (minecraft.player == null) {
            throw new IllegalStateException("No client player is loaded");
        }
        return minecraft.player;
    }

    private static Screen requireScreen(Minecraft minecraft) {
        if (minecraft.screen == null) {
            throw new IllegalStateException("No Minecraft screen is open");
        }
        return minecraft.screen;
    }

    private static KeyMapping requireKey(InputController inputs, String translationKey) {
        Optional<KeyMapping> mapping = inputs.find(translationKey);
        if (mapping.isEmpty()) {
            throw new IllegalArgumentException("Unknown key binding: " + translationKey);
        }
        return mapping.get();
    }

    private static String normalizeCommand(String command) {
        return CommandDispatch.normalize(command);
    }

    private static ActionOutcome executeCommand(ControlContext context, String normalizedCommand) {
        LocalPlayer player = requirePlayer(context.minecraft());
        CommandDispatch.Result dispatch = CommandDispatch.dispatch(player, normalizedCommand);
        if (dispatch.clientError() != null) {
            return ActionOutcome.failure("Minecraft rejected the command: " + dispatch.clientError());
        }
        boolean clientHandled = dispatch.clientHandled();
        return ActionOutcome.success(
                clientHandled ? "Executed monitored client command" : "Dispatched monitored server command",
                Map.of("command", normalizedCommand, "clientHandled", clientHandled)
        );
    }

    private static Map<String, Object> commandResult(
            String command,
            boolean clientHandled,
            boolean verified,
            String acknowledgement,
            int elapsedTicks,
            List<ClientStateService.ChatRecord> feedback
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("command", command);
        data.put("clientHandled", clientHandled);
        data.put("verified", verified);
        data.put("acknowledgement", acknowledgement);
        data.put("elapsedTicks", elapsedTicks);
        data.put("feedback", List.copyOf(feedback));
        if ("unacknowledged".equals(acknowledgement) || "unverified_dispatch".equals(acknowledgement)) {
            data.put("hint", CommandDispatch.UNACKNOWLEDGED_HINT);
        }
        return data;
    }

    private static String sanitizeScreenshotName(String requestedName) {
        String name = requestedName == null || requestedName.isBlank()
                ? "cma-" + Instant.now().toString().replace(':', '-') + ".png"
                : requestedName.trim();
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return name.toLowerCase(Locale.ROOT).endsWith(".png") ? name : name + ".png";
    }

    private static void setPose(LocalPlayer player, double x, double y, double z, float yaw, float pitch) {
        float boundedPitch = Math.max(-90.0F, Math.min(90.0F, pitch));
        player.setDeltaMovement(Vec3.ZERO);
        player.setPos(x, y, z);
        player.setYRot(yaw);
        player.setXRot(boundedPitch);
        player.setYHeadRot(yaw);
        player.yRotO = yaw;
        player.xRotO = boundedPitch;
        player.yHeadRotO = yaw;
    }

    @FunctionalInterface
    private interface ImmediateOperation {
        ActionOutcome run(ControlContext context);
    }

    private abstract static class DescribedAction implements ControlAction {
        private final String type;
        private final String description;

        private DescribedAction(String type, String description) {
            this.type = type;
            this.description = description;
        }

        @Override
        public final String type() {
            return type;
        }

        @Override
        public final String describe() {
            return description;
        }
    }
}
