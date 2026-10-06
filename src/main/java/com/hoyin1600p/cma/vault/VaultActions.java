package com.hoyin1600p.cma.vault;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * Factories for the {@code vault.*} actions. Reads use the client-synced vault on the client thread and work in single
 * and multiplayer. Writes run only on the integrated server of a singleplayer world, through
 * {@code MinecraftServer.execute}; the action completes once that task has run. Arguments are validated here, before
 * an action is queued.
 */
public final class VaultActions {
    public static final String NO_INTEGRATED_SERVER =
            "vault writes require a singleplayer world; server-side testing is not supported yet";
    static final int SERVER_TIMEOUT_TICKS = 200;
    public static final int MAX_SCAN_RADIUS = 2;

    /** Finds the integrated server; injectable so the refusal path is testable without Minecraft. */
    @FunctionalInterface
    public interface ServerLookup {
        MinecraftServer find();
    }

    @FunctionalInterface
    interface ServerOperation {
        ActionOutcome run(MinecraftServer server, VaultAdapter adapter, Object vault, UUID vaultId, UUID playerId);
    }

    static final ServerLookup INTEGRATED = () -> Minecraft.getInstance().getSingleplayerServer();

    private VaultActions() {
    }

    // ------------------------------------------------------------------ reads

    public static ControlAction status() {
        return immediate("vault.status", "Report Vault Hunters integration status",
                context -> ActionOutcome.success("Vault Hunters integration status", VaultSnapshots.status(VaultAdapter.get())));
    }

    public static ControlAction state(boolean integrated) {
        VaultAdapter adapter = VaultAdapter.get();
        return action("vault.state", "Read the active vault state", ignored -> new ActionExecution() {
            private Map<String, Object> snapshot;
            private ServerTask task;

            @Override
            public ActionOutcome tick(ControlContext context) {
                return guarded(() -> {
                    if (snapshot == null) {
                        snapshot = VaultSnapshots.state(adapter, context.minecraft());
                        if (!integrated) {
                            return ActionOutcome.success("Read vault state", snapshot);
                        }
                        MinecraftServer server = INTEGRATED.find();
                        if (server == null || !(snapshot.get("region") instanceof Map<?, ?> region)) {
                            snapshot.put("integrated", Map.of("available", false, "reason", server == null
                                    ? "no integrated server (not a singleplayer world)" : "no grid region"));
                            return ActionOutcome.success("Read vault state", snapshot);
                        }
                        int regionX = (Integer) region.get("x");
                        int regionZ = (Integer) region.get("z");
                        task = ServerTask.submit(server, adapter, clientVaultId(adapter), null,
                                (s, a, vault, vaultId, playerId) -> {
                                    Map<String, Object> extras = new LinkedHashMap<>();
                                    extras.put("available", true);
                                    extras.put("regionX", regionX);
                                    extras.put("regionZ", regionZ);
                                    try {
                                        extras.put("roomTemplateId",
                                                VaultServerOps.roomTemplateId(a, vault, regionX, regionZ));
                                    } catch (RuntimeException exception) {
                                        extras.put("roomTemplateError", exception.getMessage());
                                    }
                                    return ActionOutcome.success("server extras", extras);
                                });
                        return null;
                    }
                    ActionOutcome extras = task.poll();
                    if (extras == null) {
                        return null;
                    }
                    snapshot.put("integrated", extras.success() ? extras.data()
                            : Map.of("available", false, "reason", extras.message()));
                    return ActionOutcome.success("Read vault state", snapshot);
                });
            }
        });
    }

    public static ControlAction cake() {
        VaultAdapter adapter = VaultAdapter.get();
        return immediate("vault.cake", "Read the vault cake objective", context -> {
            Object vault = VaultSnapshots.requireVault(adapter);
            Map<String, Object> cake = VaultSnapshots.cake(adapter, context.minecraft(), vault);
            return ActionOutcome.success("Vault cake state: " + cake.get("state"), cake);
        });
    }

    public static ControlAction roomScan(Integer regionX, Integer regionZ, int radius, int limit, String kinds) {
        if ((regionX == null) != (regionZ == null)) {
            throw new IllegalArgumentException("regionX and regionZ must be given together");
        }
        if (radius < 0 || radius > MAX_SCAN_RADIUS) {
            throw new IllegalArgumentException("radiusRegions must be 0.." + MAX_SCAN_RADIUS);
        }
        if (limit < 1 || limit > 512) {
            throw new IllegalArgumentException("limit must be 1..512");
        }
        Set<VaultBlockKinds.Kind> parsed = VaultBlockKinds.parse(kinds);
        VaultAdapter adapter = VaultAdapter.get();
        return action("vault.room.scan", "Scan vault region blocks", ignored -> {
            VaultRoomScan scan = new VaultRoomScan(adapter, regionX, regionZ, radius, limit, parsed);
            return context -> guarded(() -> scan.tick(context));
        });
    }

    public static ControlAction modifiersAvailable(String filter, int offset, int limit) {
        if (offset < 0 || offset > 1_000_000 || limit < 1 || limit > 512) {
            throw new IllegalArgumentException("offset must be 0..1000000 and limit 1..512");
        }
        String needle = filter == null ? "" : filter.toLowerCase(Locale.ROOT);
        VaultAdapter adapter = VaultAdapter.get();
        return immediate("vault.modifiers.available", "List registered vault modifiers", context -> {
            if (!adapter.available()) {
                return ActionOutcome.failure("Vault Hunters integration unavailable: " + adapter.unavailableReason());
            }
            VaultAdapter.Registry registry = adapter.optionals().registry;
            if (registry == null) {
                return ActionOutcome.failure("modifier registry is unavailable: "
                        + adapter.missingCapabilities().get(VaultAdapter.MODIFIER_REGISTRY));
            }
            List<String> ids = new ArrayList<>();
            if (VaultAdapter.call(registry.all, null) instanceof Stream<?> stream) {
                stream.forEach(modifier -> {
                    String id = VaultSnapshots.string(VaultAdapter.call(registry.modifierId, modifier));
                    if (id != null && id.toLowerCase(Locale.ROOT).contains(needle)) {
                        ids.add(id);
                    }
                });
            }
            ids.sort(null);
            List<String> page = ids.subList(Math.min(offset, ids.size()), Math.min(offset + limit, ids.size()));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("filter", filter == null ? "" : filter);
            data.put("total", ids.size());
            data.put("offset", offset);
            data.put("limit", limit);
            data.put("returned", page.size());
            data.put("ids", List.copyOf(page));
            return ActionOutcome.success("Listed " + page.size() + " of " + ids.size() + " vault modifier(s)", data);
        });
    }

    public static ControlAction templateCache(int limit) {
        if (limit < 1 || limit > 256) {
            throw new IllegalArgumentException("limit must be 1..256");
        }
        return serverAction("vault.template_cache", "Summarize the vault template cache", INTEGRATED,
                "vault.template_cache requires a singleplayer world (integrated server)",
                (server, adapter, vault, vaultId, playerId) -> VaultServerOps.templateCache(adapter, vault, limit));
    }

    // ----------------------------------------------------------------- writes

    public static ControlAction timeAdd(int seconds) {
        if (seconds == 0 || Math.abs((long) seconds) > VaultMath.MAX_TIME_SECONDS) {
            throw new IllegalArgumentException("seconds must be non-zero and within -86400..86400");
        }
        return write("vault.time.add", "Change vault time left by " + seconds + " s",
                (server, adapter, vault, vaultId, playerId) -> VaultServerOps.time(adapter, vault, true, seconds));
    }

    public static ControlAction timeSet(int seconds) {
        if (seconds < 0 || seconds > VaultMath.MAX_TIME_SECONDS) {
            throw new IllegalArgumentException("seconds must be 0..86400");
        }
        return write("vault.time.set", "Set vault time left to " + seconds + " s",
                (server, adapter, vault, vaultId, playerId) -> VaultServerOps.time(adapter, vault, false, seconds));
    }

    public static ControlAction timeHold(boolean enabled) {
        return write("vault.time.hold", (enabled ? "Hold" : "Release") + " the vault clock",
                (server, adapter, vault, vaultId, playerId) -> VaultServerOps.hold(adapter, vault, vaultId, enabled));
    }

    public static ControlAction modifierAdd(String id, int stacks, boolean display) {
        ResourceLocation modifier = modifierId(id);
        if (stacks < 1 || stacks > 100) {
            throw new IllegalArgumentException("stacks must be 1..100");
        }
        return write("vault.modifier.add", "Add " + stacks + " stack(s) of vault modifier " + modifier,
                (server, adapter, vault, vaultId, playerId) ->
                        VaultServerOps.addModifier(adapter, vault, modifier, stacks, display));
    }

    public static ControlAction modifierRemove(String id, Integer stacks) {
        ResourceLocation modifier = modifierId(id);
        if (stacks != null && (stacks < 1 || stacks > 100)) {
            throw new IllegalArgumentException("stacks must be 1..100 when given");
        }
        return write("vault.modifier.remove", "Remove vault modifier " + modifier,
                (server, adapter, vault, vaultId, playerId) ->
                        VaultServerOps.removeModifier(adapter, vault, modifier, stacks));
    }

    public static ControlAction objectiveComplete() {
        return write("vault.objective.complete", "Complete the main vault objective",
                (server, adapter, vault, vaultId, playerId) -> VaultServerOps.completeObjective(adapter, vault));
    }

    public static ControlAction exit(boolean complete) {
        return write("vault.exit", "Leave the vault as " + (complete ? "completed" : "bailed"),
                (server, adapter, vault, vaultId, playerId) -> VaultServerOps.exit(adapter, vault, playerId, complete));
    }

    public static ControlAction teleport(String target, Double x, Double y, Double z, Integer regionX, Integer regionZ) {
        VaultServerOps.TeleportTarget parsed = teleportTarget(target, x, y, z, regionX, regionZ);
        return write("vault.teleport", "Teleport to vault " + parsed.kind(),
                (server, adapter, vault, vaultId, playerId) ->
                        VaultServerOps.teleport(adapter, server, vault, playerId, parsed));
    }

    static VaultServerOps.TeleportTarget teleportTarget(String target, Double x, Double y, Double z,
                                                        Integer regionX, Integer regionZ) {
        String kind = target == null ? "" : target.toLowerCase(Locale.ROOT);
        boolean anyPos = x != null || y != null || z != null;
        boolean allPos = x != null && y != null && z != null;
        boolean anyRegion = regionX != null || regionZ != null;
        boolean allRegion = regionX != null && regionZ != null;
        switch (kind) {
            case "cake", "start" -> {
                if (anyPos || anyRegion) {
                    throw new IllegalArgumentException("target " + kind + " takes no x/y/z or regionX/regionZ");
                }
            }
            case "pos" -> {
                if (!allPos || anyRegion) {
                    throw new IllegalArgumentException("target pos requires x, y and z and no regionX/regionZ");
                }
                for (double value : new double[]{x, y, z}) {
                    if (!Double.isFinite(value) || Math.abs(value) > 30_000_000D) {
                        throw new IllegalArgumentException("x, y and z must be finite world coordinates");
                    }
                }
            }
            case "region" -> {
                if (!allRegion || anyPos) {
                    throw new IllegalArgumentException("target region requires regionX and regionZ and no x/y/z");
                }
            }
            default -> throw new IllegalArgumentException("target must be cake, start, pos or region");
        }
        return new VaultServerOps.TeleportTarget(kind, x, y, z, regionX, regionZ);
    }

    static ResourceLocation modifierId(String id) {
        ResourceLocation parsed = id == null ? null : ResourceLocation.tryParse(id);
        if (parsed == null || id.isBlank()) {
            throw new IllegalArgumentException("id must be a modifier resource location such as the_vault:speed");
        }
        return parsed;
    }

    private static ControlAction write(String type, String describe, ServerOperation operation) {
        return serverAction(type, describe, INTEGRATED, NO_INTEGRATED_SERVER, operation);
    }

    /**
     * A vault operation on the integrated server. The server check comes first, so a missing integrated server fails
     * the action before any client or Vault state is touched.
     */
    static ControlAction serverAction(String type, String describe, ServerLookup lookup, String noServerMessage,
                                      ServerOperation operation) {
        return action(type, describe, ignored -> new ActionExecution() {
            private ServerTask task;

            @Override
            public ActionOutcome tick(ControlContext context) {
                return guarded(() -> {
                    if (task == null) {
                        MinecraftServer server = lookup.find();
                        if (server == null) {
                            return ActionOutcome.failure(noServerMessage);
                        }
                        VaultAdapter adapter = VaultAdapter.get();
                        UUID vaultId = clientVaultId(adapter);
                        LocalPlayer player = context.minecraft().player;
                        if (player == null) {
                            return ActionOutcome.failure("no local player");
                        }
                        task = ServerTask.submit(server, adapter, vaultId, player.getUUID(), operation);
                        return null;
                    }
                    return task.poll();
                });
            }
        });
    }

    private static UUID clientVaultId(VaultAdapter adapter) {
        Object vault = VaultSnapshots.requireVault(adapter);
        return VaultSnapshots.vaultId(adapter, vault)
                .orElseThrow(() -> new IllegalStateException("the client vault has no ID yet"));
    }

    /** One server-thread task, polled from client ticks. */
    static final class ServerTask {
        private final CompletableFuture<ActionOutcome> future = new CompletableFuture<>();
        private int waited;

        static ServerTask submit(MinecraftServer server, VaultAdapter adapter, UUID vaultId, UUID playerId,
                                 ServerOperation operation) {
            ServerTask task = new ServerTask();
            server.execute(() -> {
                try {
                    Object vault = VaultServerOps.requireVault(adapter, vaultId);
                    task.future.complete(operation.run(server, adapter, vault, vaultId, playerId));
                } catch (Throwable throwable) {
                    task.future.complete(ActionOutcome.failure(message(throwable)));
                }
            });
            return task;
        }

        ActionOutcome poll() {
            if (future.isDone()) {
                return future.join();
            }
            if (++waited > SERVER_TIMEOUT_TICKS) {
                return ActionOutcome.failure("the integrated server did not run the vault operation within "
                        + SERVER_TIMEOUT_TICKS + " ticks; it may still run later");
            }
            return null;
        }
    }

    // ---------------------------------------------------------------- helpers

    @FunctionalInterface
    private interface Guarded {
        ActionOutcome run() throws Exception;
    }

    /** Expected vault failures become ordinary action failures instead of exceptions with stack traces. */
    static ActionOutcome guarded(Guarded body) {
        try {
            return body.run();
        } catch (IllegalStateException | VaultAdapter.VaultUnavailableException | VaultAdapter.VaultCallException
                 | IllegalArgumentException exception) {
            return ActionOutcome.failure(message(exception));
        } catch (LinkageError error) {
            return ActionOutcome.failure("Installed Vault Hunters is incompatible with this CMA adapter: "
                    + error.getClass().getSimpleName());
        } catch (Exception exception) {
            return ActionOutcome.failure("vault action failed: " + message(exception));
        }
    }

    static String message(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }

    @FunctionalInterface
    private interface Immediate {
        ActionOutcome run(ControlContext context) throws Exception;
    }

    private static ControlAction immediate(String type, String describe, Immediate operation) {
        return action(type, describe, ignored -> context -> guarded(() -> operation.run(context)));
    }

    @FunctionalInterface
    private interface Starter {
        ActionExecution start(ControlContext context);
    }

    private static ControlAction action(String type, String describe, Starter starter) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return describe;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return starter.start(context);
            }
        };
    }
}
