package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.edition.client.ClientCompat;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ChatFeed;
import net.minecraft.client.Minecraft;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;

final class StateActions {
    private StateActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("agent.context", "agent", true,
                "Return compact player, screen, crosshair and held-input context.",
                arguments -> SimpleAction.immediate("agent.context", "Read agent context",
                        context -> ActionOutcome.success("Context captured", snapshot(context, false, 0, 0))));
        builder.add("state.full", "state", true,
                "Read combined screen, player, crosshair, chat and controlled-input state without a framebuffer capture.",
                arguments -> {
                    long after = arguments.integer("afterSequence");
                    int limit = arguments.integer("chatLimit");
                    return SimpleAction.immediate("state.full", "Read full client state",
                            context -> ActionOutcome.success("State captured", snapshot(context, true, after, limit)));
                },
                optional("afterSequence", "integer", 0, "Last consumed chat sequence.").atLeast(0),
                optional("chatLimit", "integer", 50, "Maximum messages returned.").range(1, 100),
                optional("compact", "boolean", true, "Accepted for Forge-edition compatibility; output is always compact."));
        builder.add("state.chat", "state", true,
                "Read bounded chat, system, action-bar and directly displayed messages after a sequence cursor.",
                arguments -> {
                    long after = arguments.integer("afterSequence");
                    int limit = arguments.integer("limit");
                    return SimpleAction.immediate("state.chat", "Read chat",
                            context -> ActionOutcome.success("Chat read", chat(context.chatFeed(), after, limit)));
                },
                optional("afterSequence", "integer", 0, "Last consumed chat sequence.").atLeast(0),
                optional("limit", "integer", 50, "Maximum messages returned.").range(1, 100));
    }

    private static Map<String, Object> snapshot(ActionContext context, boolean includeChat, long after, int limit) {
        Minecraft minecraft = context.minecraft();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("edition", context.platform().edition());
        data.put("screen", Describe.screen(minecraft));
        data.put("player", Describe.player(minecraft));
        data.put("crosshair", minecraft.level == null ? Map.of("type", "none") : Describe.hit(minecraft, minecraft.hitResult));
        data.put("heldKeys", context.heldKeys().heldNames());
        data.put("hudHidden", ClientCompat.isHudHidden(minecraft));
        if (includeChat) {
            data.put("chat", chat(context.chatFeed(), after, limit));
        } else {
            data.put("latestChatSequence", context.chatFeed().latestSequence());
        }
        return data;
    }

    private static Map<String, Object> chat(ChatFeed feed, long after, int limit) {
        ChatFeed.ChatBatch batch = feed.after(after, limit);
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("messages", batch.messages());
        value.put("nextSequence", batch.nextSequence());
        value.put("truncated", batch.truncated());
        return value;
    }
}
