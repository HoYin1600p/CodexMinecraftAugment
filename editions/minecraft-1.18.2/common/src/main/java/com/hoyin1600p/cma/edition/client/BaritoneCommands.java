package com.hoyin1600p.cma.edition.client;

import com.google.gson.JsonObject;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.baritone.BaritoneService;
import com.hoyin1600p.cma.edition.control.ActionQueue;
import com.hoyin1600p.cma.edition.control.EditionAction;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Local client {@code /cma baritone status|stop|policy|goto <x> <y> <z> [radius]} commands,
 * attached under the single shared {@code cma} root literal alongside {@link BridgeCommands}.
 */
public final class BaritoneCommands<S> {
    private final ActionCatalog catalog;
    private final ActionQueue queue;
    private final Function<String, LiteralArgumentBuilder<S>> literal;
    private final BiConsumer<S, Component> feedback;
    private final BiConsumer<S, Component> error;

    public BaritoneCommands(
            ActionCatalog catalog,
            ActionQueue queue,
            Function<String, LiteralArgumentBuilder<S>> literal,
            BiConsumer<S, Component> feedback,
            BiConsumer<S, Component> error
    ) {
        this.catalog = catalog;
        this.queue = queue;
        this.literal = literal;
        this.feedback = feedback;
        this.error = error;
    }

    public LiteralArgumentBuilder<S> branch() {
        var zArg = RequiredArgumentBuilder.<S, Integer>argument("z", IntegerArgumentType.integer())
                .executes(context -> enqueueGoto(context, 0))
                .then(RequiredArgumentBuilder.<S, Integer>argument("radius", IntegerArgumentType.integer(0, 128))
                        .executes(context -> enqueueGoto(context, IntegerArgumentType.getInteger(context, "radius"))));

        return literal.apply("baritone")
                .then(literal.apply("status").executes(this::status))
                .then(literal.apply("stop").executes(context -> enqueue(context, "baritone.stop", new JsonObject())))
                .then(literal.apply("policy").executes(context -> enqueue(context, "baritone.policy", new JsonObject())))
                .then(literal.apply("goto")
                        .then(RequiredArgumentBuilder.<S, Integer>argument("x", IntegerArgumentType.integer())
                                .then(RequiredArgumentBuilder.<S, Integer>argument("y", IntegerArgumentType.integer())
                                        .then(zArg))));
    }

    private int status(CommandContext<S> context) {
        Map<String, Object> status = BaritoneService.get().status();
        String goal = String.valueOf(status.getOrDefault("goal", ""));
        String source = String.valueOf(status.getOrDefault("runtimeSource", ""));
        String err = String.valueOf(status.getOrDefault("error", ""));
        String text = String.format(
                Locale.ROOT,
                "Baritone %s initialized=%s enabled=%s pathing=%s goal=%s source=%s policy=%s error=%s",
                status.getOrDefault("pinnedVersion", "unknown"),
                status.get("initialized"),
                status.get("enabled"),
                status.get("pathing"),
                goal.isBlank() ? "none" : goal,
                source.isBlank() ? "unknown" : source,
                status.get("policy"),
                err.isBlank() ? "none" : err
        );
        feedback.accept(context.getSource(), new TextComponent(text));
        return 1;
    }

    private int enqueueGoto(CommandContext<S> context, int radius) {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("x", IntegerArgumentType.getInteger(context, "x"));
        arguments.addProperty("y", IntegerArgumentType.getInteger(context, "y"));
        arguments.addProperty("z", IntegerArgumentType.getInteger(context, "z"));
        arguments.addProperty("radius", radius);
        arguments.addProperty("maximumFallbackRadius", radius);
        return enqueue(context, "baritone.goto", arguments);
    }

    private int enqueue(CommandContext<S> context, String actionName, JsonObject arguments) {
        try {
            EditionAction action = catalog.create(actionName, arguments);
            UUID id = queue.submit("command", action);
            feedback.accept(context.getSource(), new TextComponent("CMA queued " + action.describe() + " (" + id + ")"));
            return 1;
        } catch (RuntimeException exception) {
            error.accept(context.getSource(), new TextComponent("CMA Baritone command failed: " + exception.getMessage()));
            return 0;
        }
    }
}
