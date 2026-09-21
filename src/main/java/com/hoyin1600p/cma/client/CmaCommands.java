package com.hoyin1600p.cma.client;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.baritone.BaritoneActions;
import com.hoyin1600p.cma.baritone.BaritoneIntegration;
import com.hoyin1600p.cma.benchmark.BenchmarkActions;
import com.hoyin1600p.cma.control.ControlService;
import com.hoyin1600p.cma.control.MinecraftActions;
import com.hoyin1600p.cma.diagnostic.DiagnosticActions;
import com.hoyin1600p.cma.observation.ObservationActions;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.TextComponent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

public final class CmaCommands {
    private static final String SOURCE = "local-command";

    private CmaCommands() {
    }

    public static void register(RegisterClientCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("cma");
        root.then(Commands.literal("status").executes(CmaCommands::status));
        root.then(Commands.literal("result")
                .then(Commands.argument("id", StringArgumentType.word()).executes(CmaCommands::result)));
        root.then(Commands.literal("cancel")
                .then(Commands.literal("all")
                        .executes(context -> send(context, "Cancelled " + service().cancelAll() + " request(s)")))
                .then(Commands.argument("id", StringArgumentType.word()).executes(CmaCommands::cancel)));
        root.then(Commands.literal("reset")
                .executes(context -> send(context, "Emergency reset affected " + service().emergencyReset() + " item(s)")));
        root.then(Commands.literal("message")
                .then(Commands.argument("text", StringArgumentType.greedyString())
                        .executes(context -> enqueue(context, MinecraftActions.displayMessage(
                                StringArgumentType.getString(context, "text"))))));
        root.then(Commands.literal("chat")
                .then(Commands.argument("text", StringArgumentType.greedyString())
                        .executes(context -> enqueue(context, MinecraftActions.sendChat(
                                StringArgumentType.getString(context, "text"))))));
        root.then(Commands.literal("command")
                .then(Commands.argument("command", StringArgumentType.greedyString())
                        .executes(context -> enqueue(context, MinecraftActions.runCommand(
                                StringArgumentType.getString(context, "command"))))));
        root.then(Commands.literal("look")
                .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                        .then(Commands.argument("pitch", FloatArgumentType.floatArg(-90.0F, 90.0F))
                                .executes(context -> enqueue(context, MinecraftActions.setView(
                                        FloatArgumentType.getFloat(context, "yaw"),
                                        FloatArgumentType.getFloat(context, "pitch")))))));
        root.then(teleportCommand());
        root.then(moveCommand());
        root.then(keyCommand());
        root.then(mouseCommand());
        root.then(uiCommand());
        root.then(observeCommand());
        root.then(baritoneCommand());
        root.then(benchmarkCommand());
        root.then(diagnosticsCommand());
        root.then(shaderCommand());
        root.then(distantHorizonsCommand());
        root.then(inputCommand());
        root.then(clientStateCommand());
        root.then(bridgeCommand());
        root.then(scenarioCommand());
        root.then(WorldCommands.command(CmaCommands::enqueue));
        root.then(Commands.literal("wait")
                .then(Commands.argument("ticks", IntegerArgumentType.integer(0, 72000))
                        .executes(context -> enqueue(context, MinecraftActions.waitTicks(
                                IntegerArgumentType.getInteger(context, "ticks"))))));
        root.then(Commands.literal("screenshot")
                .executes(context -> enqueue(context, MinecraftActions.screenshot(null)))
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(context -> enqueue(context, MinecraftActions.screenshot(
                                StringArgumentType.getString(context, "name"))))));
        root.then(Commands.literal("profile")
                .then(Commands.literal("start").executes(context -> enqueue(context, MinecraftActions.profileStart())))
                .then(Commands.literal("stop").executes(context -> enqueue(context, MinecraftActions.profileStop())))
                .then(Commands.literal("last").executes(context -> enqueue(context, MinecraftActions.profileReport())))
                .then(Commands.literal("timed")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .then(Commands.argument("ticks", IntegerArgumentType.integer(20, 144000))
                                        .executes(context -> enqueue(context, MinecraftActions.profileTimed(
                                                StringArgumentType.getString(context, "name"),
                                                IntegerArgumentType.getInteger(context, "ticks"))))))));
        root.then(Commands.literal("debug")
                .executes(context -> enqueue(context, MinecraftActions.debugSnapshot())));
        event.getDispatcher().register(root);
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teleportCommand() {
        return Commands.literal("tp")
                .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                        .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                .then(Commands.argument("z", DoubleArgumentType.doubleArg())
                                        .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                                                .then(Commands.argument("pitch", FloatArgumentType.floatArg(-90.0F, 90.0F))
                                                        .executes(context -> enqueue(context, MinecraftActions.teleport(
                                                                DoubleArgumentType.getDouble(context, "x"),
                                                                DoubleArgumentType.getDouble(context, "y"),
                                                                DoubleArgumentType.getDouble(context, "z"),
                                                                FloatArgumentType.getFloat(context, "yaw"),
                                                                FloatArgumentType.getFloat(context, "pitch")))))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> moveCommand() {
        return Commands.literal("move")
                .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                        .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                .then(Commands.argument("z", DoubleArgumentType.doubleArg())
                                        .then(Commands.argument("speed", DoubleArgumentType.doubleArg(0.1D))
                                                .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                                                        .then(Commands.argument("pitch", FloatArgumentType.floatArg(-90.0F, 90.0F))
                                                                .executes(context -> enqueue(context, MinecraftActions.moveTo(
                                                                        DoubleArgumentType.getDouble(context, "x"),
                                                                        DoubleArgumentType.getDouble(context, "y"),
                                                                        DoubleArgumentType.getDouble(context, "z"),
                                                                        FloatArgumentType.getFloat(context, "yaw"),
                                                                        FloatArgumentType.getFloat(context, "pitch"),
                                                                        DoubleArgumentType.getDouble(context, "speed"))))))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> keyCommand() {
        return Commands.literal("key")
                .then(Commands.literal("press")
                        .then(Commands.argument("translationKey", StringArgumentType.word())
                                .executes(context -> enqueue(context, MinecraftActions.setKey(
                                        StringArgumentType.getString(context, "translationKey"), true)))))
                .then(Commands.literal("release")
                        .then(Commands.argument("translationKey", StringArgumentType.word())
                                .executes(context -> enqueue(context, MinecraftActions.setKey(
                                        StringArgumentType.getString(context, "translationKey"), false)))))
                .then(Commands.literal("tap")
                        .then(Commands.argument("translationKey", StringArgumentType.word())
                                .executes(context -> enqueue(context, MinecraftActions.tapKey(
                                        StringArgumentType.getString(context, "translationKey"), 1)))
                                .then(Commands.argument("ticks", IntegerArgumentType.integer(1, 1200))
                                        .executes(context -> enqueue(context, MinecraftActions.tapKey(
                                                StringArgumentType.getString(context, "translationKey"),
                                                IntegerArgumentType.getInteger(context, "ticks")))))))
                .then(Commands.literal("releaseAll")
                        .executes(context -> enqueue(context, MinecraftActions.releaseInputs())));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> mouseCommand() {
        return Commands.literal("mouse")
                .then(Commands.literal("scroll")
                        .then(Commands.argument("vertical", DoubleArgumentType.doubleArg(-100.0D, 100.0D))
                                .executes(context -> enqueue(context, MinecraftActions.scrollMouse(
                                        DoubleArgumentType.getDouble(context, "vertical"), 0.0D)))
                                .then(Commands.argument("horizontal", DoubleArgumentType.doubleArg(-100.0D, 100.0D))
                                        .executes(context -> enqueue(context, MinecraftActions.scrollMouse(
                                                DoubleArgumentType.getDouble(context, "vertical"),
                                                DoubleArgumentType.getDouble(context, "horizontal")))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> uiCommand() {
        LiteralArgumentBuilder<CommandSourceStack> ui = Commands.literal("ui");
        ui.then(Commands.literal("click")
                .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                        .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                .then(Commands.argument("button", IntegerArgumentType.integer(0, 16))
                                        .executes(context -> enqueue(context, MinecraftActions.clickScreen(
                                                DoubleArgumentType.getDouble(context, "x"),
                                                DoubleArgumentType.getDouble(context, "y"),
                                                IntegerArgumentType.getInteger(context, "button"))))))));
        ui.then(Commands.literal("scroll")
                .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                        .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                .then(Commands.argument("amount", DoubleArgumentType.doubleArg())
                                        .executes(context -> enqueue(context, MinecraftActions.scrollScreen(
                                                DoubleArgumentType.getDouble(context, "x"),
                                                DoubleArgumentType.getDouble(context, "y"),
                                                DoubleArgumentType.getDouble(context, "amount"))))))));
        ui.then(Commands.literal("key")
                .then(Commands.argument("keyCode", IntegerArgumentType.integer())
                        .then(Commands.argument("scanCode", IntegerArgumentType.integer())
                                .then(Commands.argument("modifiers", IntegerArgumentType.integer())
                                        .executes(context -> enqueue(context, MinecraftActions.pressScreenKey(
                                                IntegerArgumentType.getInteger(context, "keyCode"),
                                                IntegerArgumentType.getInteger(context, "scanCode"),
                                                IntegerArgumentType.getInteger(context, "modifiers"))))))));
        ui.then(Commands.literal("type")
                .then(Commands.argument("text", StringArgumentType.greedyString())
                        .executes(context -> enqueue(context, MinecraftActions.typeScreenText(
                                StringArgumentType.getString(context, "text"))))));
        return ui;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> observeCommand() {
        LiteralArgumentBuilder<CommandSourceStack> observe = Commands.literal("observe")
                .executes(context -> enqueue(context, ObservationActions.capture("local_command")));
        observe.then(Commands.literal("capture")
                .executes(context -> enqueue(context, ObservationActions.capture("local_command")))
                .then(Commands.argument("reason", StringArgumentType.greedyString())
                        .executes(context -> enqueue(context, ObservationActions.capture(
                                StringArgumentType.getString(context, "reason"))))));
        observe.then(Commands.literal("status")
                .executes(CmaCommands::observationStatus));
        observe.then(Commands.literal("click")
                .then(Commands.argument("frameId", LongArgumentType.longArg(1L))
                        .then(Commands.argument("elementId", StringArgumentType.word())
                                .executes(context -> enqueue(context, ObservationActions.clickElement(
                                        LongArgumentType.getLong(context, "frameId"),
                                        StringArgumentType.getString(context, "elementId"),
                                        0)))
                                .then(Commands.argument("button", IntegerArgumentType.integer(0, 16))
                                        .executes(context -> enqueue(context, ObservationActions.clickElement(
                                                LongArgumentType.getLong(context, "frameId"),
                                                StringArgumentType.getString(context, "elementId"),
                                                IntegerArgumentType.getInteger(context, "button"))))))));
        return observe;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> baritoneCommand() {
        LiteralArgumentBuilder<CommandSourceStack> baritone = Commands.literal("baritone");
        baritone.then(Commands.literal("status").executes(CmaCommands::baritoneStatus));
        baritone.then(Commands.literal("stop")
                .executes(context -> enqueue(context, BaritoneActions.stop(CodexMinecraftAugment.baritone()))));
        baritone.then(Commands.literal("policy")
                .executes(context -> enqueue(context, BaritoneActions.applyPolicy(CodexMinecraftAugment.baritone()))));
        var destination = Commands.argument("z", IntegerArgumentType.integer())
                .executes(context -> enqueue(context, BaritoneActions.navigateTo(
                        CodexMinecraftAugment.baritone(),
                        blockPos(context),
                        0)))
                .then(Commands.argument("radius", IntegerArgumentType.integer(0, 128))
                        .executes(context -> enqueue(context, BaritoneActions.navigateTo(
                                CodexMinecraftAugment.baritone(),
                                blockPos(context),
                                IntegerArgumentType.getInteger(context, "radius")))));
        baritone.then(Commands.literal("goto")
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                .then(destination))));
        return baritone;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> benchmarkCommand() {
        LiteralArgumentBuilder<CommandSourceStack> benchmark = Commands.literal("benchmark");
        benchmark.then(Commands.literal("status")
                .executes(context -> enqueue(context, BenchmarkActions.status())));
        benchmark.then(Commands.literal("abort")
                .executes(context -> enqueue(context, BenchmarkActions.abort())));
        benchmark.then(benchmarkRunCommand("flight", "runs", 100));
        benchmark.then(benchmarkRunCommand("compare", "cycles", 20));
        benchmark.then(benchmarkRunCommand("compare-exact", "trialsPerCondition", 20));
        benchmark.then(benchmarkRunCommand("render-sweep", "runs", 100));
        benchmark.then(benchmarkRunCommand("warm-streaming", "runs", 100));
        benchmark.then(benchmarkRunCommand("cold-generation", "runs", 1));
        benchmark.then(benchmarkRunCommand("boundary-churn", "runs", 100));
        benchmark.then(benchmarkRunCommand("create-simulation", "runs", 100));
        benchmark.then(benchmarkRunCommand("mixed-worst-case", "runs", 100));
        benchmark.then(Commands.literal("diagnose")
                .then(Commands.argument("profile", StringArgumentType.word())
                        .executes(context -> enqueue(context, BenchmarkActions.run(
                                "diagnose", StringArgumentType.getString(context, "profile"),
                                1, "", 144000, true)))));
        benchmark.then(Commands.literal("route")
                .then(Commands.argument("profile", StringArgumentType.word())
                        .then(Commands.argument("file", StringArgumentType.string())
                                .executes(context -> enqueue(context, BenchmarkActions.run(
                                        "route", StringArgumentType.getString(context, "profile"),
                                        1, StringArgumentType.getString(context, "file"),
                                        144000, true))))));
        return benchmark;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> benchmarkRunCommand(
            String mode,
            String countName,
            int maximum
    ) {
        return Commands.literal(mode)
                .then(Commands.argument("profile", StringArgumentType.word())
                        .executes(context -> enqueue(context, BenchmarkActions.run(
                                mode, StringArgumentType.getString(context, "profile"),
                                1, "", 144000, true)))
                        .then(Commands.argument(countName, IntegerArgumentType.integer(1, maximum))
                                .executes(context -> enqueue(context, BenchmarkActions.run(
                                        mode, StringArgumentType.getString(context, "profile"),
                                        IntegerArgumentType.getInteger(context, countName),
                                        "", 144000, true)))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> diagnosticsCommand() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("diagnostics");
        root.then(Commands.literal("snapshot")
                .executes(context -> enqueue(context, DiagnosticActions.snapshot())));
        root.then(Commands.literal("threads")
                .executes(context -> enqueue(context, DiagnosticActions.threadDump())));
        root.then(Commands.literal("render")
                .executes(context -> enqueue(context, DiagnosticActions.renderStatus())));
        root.then(Commands.literal("marker")
                .then(Commands.argument("message", StringArgumentType.greedyString())
                        .executes(context -> enqueue(context, DiagnosticActions.marker(
                                StringArgumentType.getString(context, "message"))))));
        root.then(Commands.literal("bundle")
                .executes(context -> enqueue(context, DiagnosticActions.bundle("manual")))
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(context -> enqueue(context, DiagnosticActions.bundle(
                                StringArgumentType.getString(context, "name"))))));
        return root;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> shaderCommand() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("shader");
        root.then(Commands.literal("status")
                .executes(context -> enqueue(context, DiagnosticActions.renderStatus())));
        root.then(Commands.literal("set")
                .then(Commands.argument("enabled", BoolArgumentType.bool())
                        .executes(context -> enqueue(context, DiagnosticActions.setShaders(
                                BoolArgumentType.getBool(context, "enabled"))))));
        root.then(Commands.literal("reload")
                .executes(context -> enqueue(context, DiagnosticActions.reloadShaders())));
        root.then(Commands.literal("select")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .executes(context -> enqueue(context, DiagnosticActions.selectShaderPack(
                                StringArgumentType.getString(context, "pack"))))));
        root.then(Commands.literal("option")
                .then(Commands.argument("option", StringArgumentType.word())
                        .then(Commands.argument("value", StringArgumentType.string())
                                .executes(context -> enqueue(context, DiagnosticActions.setShaderOption(
                                        StringArgumentType.getString(context, "option"),
                                        StringArgumentType.getString(context, "value")))))));
        return root;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> distantHorizonsCommand() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("dh");
        root.then(Commands.literal("status")
                .executes(context -> enqueue(context, DiagnosticActions.renderStatus())));
        root.then(Commands.literal("set")
                .then(Commands.argument("enabled", BoolArgumentType.bool())
                        .executes(context -> enqueue(context, DiagnosticActions.setDistantHorizons(
                                BoolArgumentType.getBool(context, "enabled"))))));
        root.then(Commands.literal("rebuild")
                .then(Commands.argument("radius", IntegerArgumentType.integer(1, 64))
                        .executes(context -> enqueue(context, DiagnosticActions.rebuildDistantHorizons(
                                IntegerArgumentType.getInteger(context, "radius"))))));
        return root;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> inputCommand() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("input");
        root.then(Commands.literal("trace")
                .then(Commands.argument("enabled", BoolArgumentType.bool())
                        .executes(context -> enqueue(context, DiagnosticActions.setInputTrace(
                                BoolArgumentType.getBool(context, "enabled"))))));
        root.then(Commands.literal("bindings")
                .then(Commands.argument("key", IntegerArgumentType.integer())
                        .executes(context -> enqueue(context, DiagnosticActions.inputBindings(
                                IntegerArgumentType.getInteger(context, "key"), 0)))
                        .then(Commands.argument("scanCode", IntegerArgumentType.integer())
                                .executes(context -> enqueue(context, DiagnosticActions.inputBindings(
                                        IntegerArgumentType.getInteger(context, "key"),
                                        IntegerArgumentType.getInteger(context, "scanCode")))))));
        root.then(Commands.literal("recent")
                .executes(context -> enqueue(context, DiagnosticActions.inputRecent(64)))
                .then(Commands.argument("limit", IntegerArgumentType.integer(1, 512))
                        .executes(context -> enqueue(context, DiagnosticActions.inputRecent(
                                IntegerArgumentType.getInteger(context, "limit"))))));
        root.then(Commands.literal("conflicts")
                .executes(context -> enqueue(context, DiagnosticActions.inputConflicts())));
        return root;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> clientStateCommand() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("client");
        root.then(Commands.literal("fullscreen")
                .then(Commands.argument("enabled", BoolArgumentType.bool())
                        .executes(context -> enqueue(context, MinecraftActions.setFullscreen(
                                BoolArgumentType.getBool(context, "enabled"))))));
        root.then(Commands.literal("resize")
                .then(Commands.argument("width", IntegerArgumentType.integer(320, 16384))
                        .then(Commands.argument("height", IntegerArgumentType.integer(240, 16384))
                                .executes(context -> enqueue(context, MinecraftActions.resizeWindow(
                                        IntegerArgumentType.getInteger(context, "width"),
                                        IntegerArgumentType.getInteger(context, "height")))))));
        root.then(Commands.literal("hud")
                .then(Commands.argument("hidden", BoolArgumentType.bool())
                        .executes(context -> enqueue(context, MinecraftActions.setHudHidden(
                                BoolArgumentType.getBool(context, "hidden"))))));
        root.then(Commands.literal("renderDistance")
                .then(Commands.argument("chunks", IntegerArgumentType.integer(2, 64))
                        .executes(context -> enqueue(context, MinecraftActions.setRenderDistance(
                                IntegerArgumentType.getInteger(context, "chunks"))))));
        root.then(Commands.literal("reloadResources")
                .executes(context -> enqueue(context, MinecraftActions.reloadResources())));
        return root;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> bridgeCommand() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("bridge");
        root.then(Commands.literal("status")
                .executes(context -> send(context, "Bridge " + CodexMinecraftAugment.bridge().status())));
        root.then(Commands.literal("start").executes(context -> {
            try {
                return send(context, "Bridge started " + CodexMinecraftAugment.bridge().start());
            } catch (Exception exception) {
                return send(context, "Unable to start bridge: " + exception.getMessage());
            }
        }));
        root.then(Commands.literal("stop")
                .executes(context -> send(context,
                        "Bridge stopped; cancellation requested for " + CodexMinecraftAugment.bridge().stop()
                                + " bridge action(s)")));
        root.then(Commands.literal("arm").executes(context -> {
            try {
                return send(context, "Bridge armed " + CodexMinecraftAugment.bridge().arm());
            } catch (Exception exception) {
                return send(context, "Unable to arm bridge: " + exception.getMessage());
            }
        }));
        root.then(Commands.literal("disarm")
                .executes(context -> send(context,
                        "Bridge disarmed; cancellation requested for " + CodexMinecraftAugment.bridge().disarm()
                                + " bridge action(s)")));
        root.then(Commands.literal("token")
                .then(Commands.literal("rotate").executes(context -> {
                    try {
                        return send(context, "Bridge token rotated " + CodexMinecraftAugment.bridge().rotateToken());
                    } catch (Exception exception) {
                        return send(context, "Unable to rotate bridge token: " + exception.getMessage());
                    }
                })));
        return root;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> scenarioCommand() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("scenario");
        root.then(Commands.literal("list").executes(context -> {
            try {
                return send(context, "Scenarios: " + CodexMinecraftAugment.scenarios().list(
                        net.minecraft.client.Minecraft.getInstance()));
            } catch (Exception exception) {
                return send(context, "Unable to list scenarios: " + exception);
            }
        }));
        root.then(Commands.literal("actions")
                .executes(context -> send(context, "Scenario actions: "
                        + CodexMinecraftAugment.scenarios().catalog().actionNames())));
        root.then(Commands.literal("validate")
                .then(Commands.argument("name", StringArgumentType.word()).executes(context -> {
                    try {
                        return send(context, "Valid scenario: " + CodexMinecraftAugment.scenarios().validate(
                                net.minecraft.client.Minecraft.getInstance(),
                                StringArgumentType.getString(context, "name")));
                    } catch (Exception exception) {
                        return send(context, "Invalid scenario: " + exception.getMessage());
                    }
                })));
        root.then(Commands.literal("run")
                .then(Commands.argument("name", StringArgumentType.word()).executes(context -> {
                    try {
                        return enqueue(context, CodexMinecraftAugment.scenarios().run(
                                net.minecraft.client.Minecraft.getInstance(),
                                StringArgumentType.getString(context, "name")));
                    } catch (Exception exception) {
                        return send(context, "Unable to run scenario: " + exception.getMessage());
                    }
                })));
        return root;
    }

    private static BlockPos blockPos(CommandContext<CommandSourceStack> context) {
        return new BlockPos(
                IntegerArgumentType.getInteger(context, "x"),
                IntegerArgumentType.getInteger(context, "y"),
                IntegerArgumentType.getInteger(context, "z")
        );
    }

    private static int baritoneStatus(CommandContext<CommandSourceStack> context) {
        BaritoneIntegration.Status status = CodexMinecraftAugment.baritone().status();
        return send(context, String.format(
                Locale.ROOT,
                "Baritone %s initialized=%s enabled=%s pathing=%s goal=%s source=%s policy=%s error=%s",
                BaritoneIntegration.VERSION,
                status.initialized(),
                status.enabled(),
                status.pathing(),
                status.goal().isBlank() ? "none" : status.goal(),
                status.runtimeSource().isBlank() ? "unknown" : status.runtimeSource(),
                status.policy(),
                status.error().isBlank() ? "none" : status.error()
        ));
    }

    private static int observationStatus(CommandContext<CommandSourceStack> context) {
        var status = CodexMinecraftAugment.observations().status();
        return send(context, String.format(
                Locale.ROOT,
                "observations frame=%d captures=%d failures=%d coalesced=%d widgets=%d latest=%.2f ms average=%.2f ms manifest=%s",
                status.latestFrameId(),
                status.completedCaptures(),
                status.failedCaptures(),
                status.coalescedRequests(),
                status.latestWidgetCount(),
                status.latestTotalMilliseconds(),
                status.averageTotalMilliseconds(),
                status.latestManifestPath().isBlank() ? "not captured" : status.latestManifestPath()
        ));
    }

    private static int enqueue(CommandContext<CommandSourceStack> context, com.hoyin1600p.cma.api.ControlAction action) {
        UUID id = service().submit(SOURCE, action);
        return send(context, "Queued " + action.type() + " as " + id);
    }

    private static int status(CommandContext<CommandSourceStack> context) {
        Optional<ControlResult> active = service().active();
        String message = "CMA queued=" + service().queuedCount()
                + ", active=" + active.map(value -> value.actionType() + " " + value.id()).orElse("none")
                + ", heldKeys=" + service().inputs().controlledKeys();
        return send(context, message);
    }

    private static int result(CommandContext<CommandSourceStack> context) {
        UUID id = parseId(context, "id");
        Optional<ControlResult> result = service().result(id);
        if (result.isEmpty()) {
            return send(context, "No CMA request found for " + id);
        }
        ControlResult value = result.get();
        return send(context, String.format(
                Locale.ROOT,
                "%s %s: %s data=%s",
                value.status(),
                value.actionType(),
                value.message(),
                value.data()
        ));
    }

    private static int cancel(CommandContext<CommandSourceStack> context) {
        UUID id = parseId(context, "id");
        return send(context, service().cancel(id) ? "Cancellation requested for " + id : "Unable to cancel " + id);
    }

    private static UUID parseId(CommandContext<CommandSourceStack> context, String argument) {
        try {
            return UUID.fromString(StringArgumentType.getString(context, argument));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid UUID", exception);
        }
    }

    private static ControlService service() {
        return CodexMinecraftAugment.control();
    }

    private static int send(CommandContext<CommandSourceStack> context, String message) {
        context.getSource().sendSuccess(new TextComponent("CMA: " + message), false);
        return 1;
    }
}
