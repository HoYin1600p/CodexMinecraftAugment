package com.hoyin1600p.cma.client;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.baritone.BaritoneActions;
import com.hoyin1600p.cma.baritone.BaritoneIntegration;
import com.hoyin1600p.cma.control.ControlService;
import com.hoyin1600p.cma.control.MinecraftActions;
import com.hoyin1600p.cma.observation.ObservationActions;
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
        root.then(uiCommand());
        root.then(observeCommand());
        root.then(baritoneCommand());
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
                .then(Commands.literal("last").executes(context -> enqueue(context, MinecraftActions.profileReport()))));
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
