package com.hoyin1600p.cma.edition.client;

import com.hoyin1600p.cma.edition.bridge.BridgeController;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Local-only bridge lifecycle commands; the bridge itself can never start, stop, or rotate its token
 * (arming/disarming are also available over authenticated loopback HTTP when allowed by multiplayer policy).
 * Each loader supplies its client command source type, literal factory and feedback sinks.
 */
public final class BridgeCommands<S> {
    private final BridgeController bridge;
    private final Function<String, LiteralArgumentBuilder<S>> literal;
    private final BiConsumer<S, Component> feedback;
    private final BiConsumer<S, Component> error;

    public BridgeCommands(
            BridgeController bridge,
            Function<String, LiteralArgumentBuilder<S>> literal,
            BiConsumer<S, Component> feedback,
            BiConsumer<S, Component> error
    ) {
        this.bridge = bridge;
        this.literal = literal;
        this.feedback = feedback;
        this.error = error;
    }

    public LiteralArgumentBuilder<S> branch() {
        return literal.apply("bridge")
                .then(literal.apply("status").executes(this::status))
                .then(literal.apply("start").executes(context -> run(context, "Bridge started (disarmed)", () -> bridge.start(false))))
                .then(literal.apply("stop").executes(context -> run(context, "Bridge stopped", bridge::stop)))
                .then(literal.apply("arm").executes(context -> run(context, "Bridge armed", bridge::arm)))
                .then(literal.apply("disarm").executes(context -> run(context, "Bridge disarmed", bridge::disarm)))
                .then(literal.apply("token").then(literal.apply("rotate")
                        .executes(context -> run(context, "Bridge token rotated; bridge is disarmed", bridge::rotateToken))));
    }

    public void register(CommandDispatcher<S> dispatcher) {
        dispatcher.register(literal.apply("cma").then(branch()));
    }

    private int status(CommandContext<S> context) {
        Map<String, Object> status = bridge.status();
        feedback.accept(context.getSource(), new net.minecraft.network.chat.TextComponent("CMA bridge: running=" + status.get("running")
                + " armed=" + status.get("armed")
                + " address=" + status.getOrDefault("address", "")
                + " edition=" + status.get("edition")));
        return 1;
    }

    private int run(CommandContext<S> context, String success, BridgeOperation operation) {
        try {
            operation.run();
            feedback.accept(context.getSource(), new net.minecraft.network.chat.TextComponent("CMA: " + success));
            return 1;
        } catch (IOException | RuntimeException exception) {
            error.accept(context.getSource(), new net.minecraft.network.chat.TextComponent("CMA bridge operation failed: " + exception.getMessage()));
            return 0;
        }
    }

    @FunctionalInterface
    private interface BridgeOperation {
        void run() throws IOException;
    }
}
