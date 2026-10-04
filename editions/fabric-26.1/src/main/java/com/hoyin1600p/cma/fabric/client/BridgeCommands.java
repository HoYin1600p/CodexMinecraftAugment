package com.hoyin1600p.cma.fabric.client;

import com.hoyin1600p.cma.fabric.bridge.BridgeController;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.util.Map;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/** Local-only bridge lifecycle commands; the bridge itself can never arm, start or rotate itself. */
public final class BridgeCommands {
    private BridgeCommands() {
    }

    public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, BridgeController bridge) {
        dispatcher.register(literal("cma").then(literal("bridge")
                .then(literal("status").executes(context -> status(context, bridge)))
                .then(literal("start").executes(context -> run(context, "Bridge started (disarmed)", () -> bridge.start(false))))
                .then(literal("stop").executes(context -> run(context, "Bridge stopped", bridge::stop)))
                .then(literal("arm").executes(context -> run(context, "Bridge armed", bridge::arm)))
                .then(literal("disarm").executes(context -> run(context, "Bridge disarmed", bridge::disarm)))
                .then(literal("token").then(literal("rotate")
                        .executes(context -> run(context, "Bridge token rotated; bridge is disarmed", bridge::rotateToken))))));
    }

    private static int status(CommandContext<FabricClientCommandSource> context, BridgeController bridge) {
        Map<String, Object> status = bridge.status();
        context.getSource().sendFeedback(Component.literal("CMA bridge: running=" + status.get("running")
                + " armed=" + status.get("armed")
                + " address=" + status.getOrDefault("address", "")
                + " edition=" + status.get("edition")));
        return 1;
    }

    private static int run(CommandContext<FabricClientCommandSource> context, String success, BridgeOperation operation) {
        try {
            operation.run();
            context.getSource().sendFeedback(Component.literal("CMA: " + success));
            return 1;
        } catch (IOException | RuntimeException exception) {
            context.getSource().sendError(Component.literal("CMA bridge operation failed: " + exception.getMessage()));
            return 0;
        }
    }

    @FunctionalInterface
    private interface BridgeOperation {
        void run() throws IOException;
    }
}
