package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.edition.client.ClientCompat;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.control.ServerCommandPacing;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.ChatFeed;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

final class CommunicationActions {
    private static final int MAX_COMMAND_LENGTH = 256;

    private CommunicationActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("chat", "communication", false, "Send ordinary server-visible chat.",
                arguments -> {
                    String text = arguments.string("text");
                    return SimpleAction.immediate("chat", "Send chat", context -> {
                        Describe.requirePlayer(context.minecraft());
                        if (text.isBlank()) {
                            return ActionOutcome.failure("Chat message cannot be blank");
                        }
                        context.minecraft().player.chatSigned(text, null);
                        return ActionOutcome.success("Sent chat message");
                    });
                }, required("text", "string", "Chat text."));
        builder.add("message", "communication", false, "Display a client-only message.",
                arguments -> {
                    String text = arguments.string("text");
                    return SimpleAction.immediate("message", "Display client message", context -> {
                        ClientCompat.chat(context.minecraft()).addMessage(Component.literal(text));
                        return ActionOutcome.success("Message displayed");
                    });
                },
                required("text", "string", "Message text."));
        builder.add("command", "communication", false,
                "Send a Minecraft command and wait for acknowledgement or rejection feedback.",
                arguments -> command(
                        arguments.string("command"),
                        arguments.integer("feedbackTicks"),
                        arguments.bool("allowUnverified")),
                required("command", "string", "Command text with or without a leading slash; at most 256 characters."),
                optional("feedbackTicks", "integer", 20, "Ticks to wait for Minecraft feedback.").range(1, 100),
                optional("allowUnverified", "boolean", false,
                        "Treat a dispatch with no acknowledgement as successful but explicitly unverified."));
    }

    static SimpleAction command(String rawCommand, int feedbackTicks, boolean allowUnverified) {
        String command = rawCommand.startsWith("/") ? rawCommand.substring(1) : rawCommand;
        if (command.isBlank() || command.length() > MAX_COMMAND_LENGTH) {
            throw new IllegalArgumentException("command must contain 1 to " + MAX_COMMAND_LENGTH + " characters");
        }
        return new SimpleAction("command", "Run /" + command, context -> {
            Describe.requirePlayer(context.minecraft());
            CommandFeedback run = new CommandFeedback(command, feedbackTicks, allowUnverified,
                    context.minecraft().getSingleplayerServer() == null);
            run.sendWhenPaced(context);
            return run;
        });
    }

    private static final class CommandFeedback implements ActionRun {
        private final String command;
        private final int feedbackTicks;
        private final boolean allowUnverified;
        private final List<String> feedback = new ArrayList<>();
        private final boolean paced;
        private boolean sent;
        private long cursor;
        private int elapsedTicks;

        private CommandFeedback(String command, int feedbackTicks, boolean allowUnverified, boolean paced) {
            this.command = command;
            this.feedbackTicks = feedbackTicks;
            this.allowUnverified = allowUnverified;
            this.paced = paced;
        }

        private boolean sendWhenPaced(ActionContext context) {
            if (paced && !ServerCommandPacing.ready(System.nanoTime())) {
                return false;
            }
            var player = context.minecraft().player;
            if (player == null || player.connection == null) {
                throw new IllegalStateException("Player disconnected before paced command could be sent");
            }
            cursor = context.chatFeed().latestSequence();
            if (!player.commandUnsigned(command)) {
                player.commandSigned(command, null);
            }
            ServerCommandPacing.recordSent(System.nanoTime());
            sent = true;
            return true;
        }

        @Override
        public ActionOutcome tick(ActionContext context) {
            if (!sent && !sendWhenPaced(context)) {
                return null;
            }
            ChatFeed.ChatBatch batch = context.chatFeed().after(cursor, 100);
            cursor = batch.nextSequence();
            for (ChatFeed.ChatMessage message : batch.messages()) {
                if (message.overlay()) {
                    continue;
                }
                feedback.add(message.text());
                if (message.error()) {
                    return new ActionOutcome(false, "Command rejected: " + message.text(), data("rejected", true));
                }
            }
            if (!feedback.isEmpty()) {
                return ActionOutcome.success("Command acknowledged", data("acknowledged", true));
            }
            if (++elapsedTicks < feedbackTicks) {
                return null;
            }
            if (allowUnverified) {
                return ActionOutcome.success("Command dispatched without feedback", data("unverified_dispatch", false));
            }
            return new ActionOutcome(false,
                    "Command produced no feedback within " + feedbackTicks + " ticks; pass allowUnverified for silent commands",
                    data("no_feedback", false));
        }

        private Map<String, Object> data(String routing, boolean verified) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("command", command);
            value.put("routing", routing);
            value.put("verified", verified);
            value.put("feedback", List.copyOf(feedback));
            return value;
        }
    }
}
