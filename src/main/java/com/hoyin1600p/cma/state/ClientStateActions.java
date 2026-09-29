package com.hoyin1600p.cma.state;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.agent.AgentActions;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.BackgroundInput;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.inventory.InventoryService;

import java.util.LinkedHashMap;
import java.util.Map;

public final class ClientStateActions {
    private ClientStateActions() {
    }

    public static ControlAction chat(long afterSequence, int limit) {
        return readOnly("state_chat", "Read bounded incoming chat history", context -> {
            ClientStateService.ChatBatch batch = CodexMinecraftAugment.clientState()
                    .chatAfter(Math.max(0L, afterSequence), limit);
            return ActionOutcome.success("Read incoming chat history", Map.of("chat", batch));
        });
    }

    public static ControlAction players() {
        return readOnly("state_players", "Read the online player list", context -> ActionOutcome.success(
                "Read online player list",
                Map.of("players", CodexMinecraftAugment.clientState().onlinePlayers(context.minecraft()))
        ));
    }

    public static ControlAction full(long afterSequence, int chatLimit) {
        return full(afterSequence, chatLimit, false);
    }

    public static ControlAction full(long afterSequence, int chatLimit, boolean compact) {
        return readOnly("state_full", "Read combined client state without framebuffer capture", context -> {
            Map<String, Object> data = new LinkedHashMap<>(AgentActions.snapshotData(context.minecraft()));
            var inventory = InventoryService.inspect(context.minecraft());
            data.put("inventory", compact ? InventoryService.compact(inventory) : inventory);
            data.put("chat", CodexMinecraftAugment.clientState()
                    .chatAfter(Math.max(0L, afterSequence), chatLimit));
            data.put("players", CodexMinecraftAugment.clientState().onlinePlayers(context.minecraft()));
            data.put("controlledKeys", context.inputs().controlledKeys());
            BackgroundInput.refresh(context.minecraft());
            data.put("screenEpoch", BackgroundInput.screenEpoch());
            return ActionOutcome.success("Captured combined client state", data);
        });
    }

    private static ControlAction readOnly(String type, String description, Reader reader) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return description;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> reader.read(tickContext);
            }
        };
    }

    @FunctionalInterface
    private interface Reader {
        ActionOutcome read(ControlContext context);
    }
}
