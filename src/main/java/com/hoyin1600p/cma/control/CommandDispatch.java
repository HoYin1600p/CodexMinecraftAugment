package com.hoyin1600p.cma.control;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandRuntimeException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.TextComponent;
import net.minecraftforge.client.ClientCommandHandler;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Dispatches a slash command the way Forge's {@link ClientCommandHandler#sendMessage(String)} does, but reports
 * what actually happened. Forge merges every server command into the client dispatcher with an executor that
 * forwards it through {@link LocalPlayer#chat(String)}, so {@code sendMessage} returns {@code true} for ordinary
 * server commands and posts client-side parse errors straight to the chat GUI where no chat event sees them.
 */
public final class CommandDispatch {
    /** ServerboundChatPacket silently truncates longer messages. */
    public static final int MAX_CHAT_LENGTH = 256;

    private static final AtomicLong OUTGOING_CHAT = new AtomicLong();

    private CommandDispatch() {
    }

    /** Called by {@code LocalPlayerChatMixin} for every outgoing chat packet. */
    public static void recordOutgoingChat() {
        OUTGOING_CHAT.incrementAndGet();
    }

    /** Explains an acknowledgement-less command; vanilla sends no feedback for no-op commands. */
    public static final String UNACKNOWLEDGED_HINT = "Minecraft sent no feedback. Vanilla stays silent for commands "
            + "that change nothing (for example /gamemode creative when already in creative, or /effect clear with "
            + "no effects), so this does not necessarily mean failure. Verify through a state read "
            + "(state.player, state.full) or pass allowUnverified=true when the command may legitimately be a no-op.";

    public static String normalize(String command) {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("Command cannot be blank");
        }
        String trimmed = command.trim();
        String normalized = trimmed.startsWith("/") ? trimmed : "/" + trimmed;
        if (normalized.length() > MAX_CHAT_LENGTH) {
            throw new IllegalArgumentException("Command is " + normalized.length()
                    + " characters; Minecraft truncates chat commands at " + MAX_CHAT_LENGTH
                    + ". Split it into shorter commands.");
        }
        return normalized;
    }

    /**
     * @param clientHandled true only when a client-registered command ran locally (or failed locally) and nothing
     *                      was sent to the server
     * @param clientError   the local parse or execution error, or null
     */
    public record Result(boolean clientHandled, String clientError) {
        public boolean forwarded() {
            return !clientHandled;
        }
    }

    public static Result dispatch(LocalPlayer player, String normalizedCommand) {
        CommandDispatcher<CommandSourceStack> dispatcher = ClientCommandHandler.getDispatcher();
        if (dispatcher == null) {
            player.chat(normalizedCommand);
            return new Result(false, null);
        }
        long outgoingBefore = OUTGOING_CHAT.get();
        StringReader reader = new StringReader(normalizedCommand);
        reader.skip();
        try {
            dispatcher.execute(reader, ClientCommandHandler.getSource());
        } catch (CommandSyntaxException syntax) {
            if (syntax.getType() == CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand()
                    || syntax.getType() == CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownArgument()) {
                player.chat(normalizedCommand);
                return new Result(false, null);
            }
            return localFailure(player, syntax.getMessage());
        } catch (CommandRuntimeException runtime) {
            return localFailure(player, runtime.getComponent().getString());
        } catch (Exception generic) {
            return localFailure(player, generic.getMessage() == null ? generic.getClass().getName() : generic.getMessage());
        }
        return new Result(OUTGOING_CHAT.get() == outgoingBefore, null);
    }

    private static Result localFailure(LocalPlayer player, String message) {
        player.displayClientMessage(new TextComponent(message).withStyle(ChatFormatting.RED), false);
        return new Result(true, message);
    }
}
