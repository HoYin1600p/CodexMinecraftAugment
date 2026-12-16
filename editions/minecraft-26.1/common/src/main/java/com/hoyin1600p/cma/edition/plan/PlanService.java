package com.hoyin1600p.cma.edition.plan;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import com.hoyin1600p.cma.edition.baritone.BaritoneService;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.EditionAction;
import com.hoyin1600p.cma.edition.control.BridgeGateway;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.transport.BridgeEventLog;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.BlockHitResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Executes bounded multi-action plans entirely on the Minecraft client tick loop. */
public final class PlanService {
    private static final Logger LOGGER = LoggerFactory.getLogger("cma/plan");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping()
            .registerTypeAdapter(Instant.class,
                    (JsonSerializer<Instant>) (value, type, context) -> new JsonPrimitive(value.toString()))
            .create();
    private static final int MAX_RETAINED_RUNS = 256;
    /** Bound on saved outputs returned in snapshots so a plan cannot turn every poll into a large response. */
    private static final int MAX_OUTPUT_CHARS = 16_384;
    /**
     * Journal appends happen on every step event and heartbeat, from the client thread. One ordered daemon writer
     * keeps that disk I/O out of the tick loop (and out of benchmark frame timings), like {@code AuditLog}.
     */
    private static final java.util.concurrent.ExecutorService JOURNAL_WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "cma-plan-journal");
                thread.setDaemon(true);
                return thread;
            });

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            JOURNAL_WRITER.shutdown();
            try {
                JOURNAL_WRITER.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }, "cma-plan-journal-flush"));
    }

    private final BridgeGateway gateway;
    private final ActionCatalog catalog;
    private final Set<String> readOnlyActions;
    private final BridgeEventLog bridgeEvents;
    private final Map<UUID, PlanRun> runs = new LinkedHashMap<>();

    private UUID activePlanId;

    public PlanService(BridgeGateway gateway, ActionCatalog catalog, Set<String> readOnlyActions,
                       BridgeEventLog bridgeEvents) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.readOnlyActions = Set.copyOf(Objects.requireNonNull(readOnlyActions, "readOnlyActions"));
        this.bridgeEvents = Objects.requireNonNull(bridgeEvents, "bridgeEvents");
    }

    public synchronized Submission submit(UUID planId, PlanDefinition definition, String signature) {
        return submit(planId, definition, signature, () -> true);
    }

    public synchronized Submission submit(UUID planId, PlanDefinition definition, String signature,
                                           java.util.function.BooleanSupplier authorized) {

        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(definition, "definition");
        String boundedSignature = Objects.requireNonNull(signature, "signature");
        Objects.requireNonNull(authorized, "authorized");
        reconcileActive();
        PlanRun existing = runs.get(planId);
        if (existing != null) {
            if (!existing.signature.equals(boundedSignature)) {
                throw new PlanConflictException("planId was already used with different content");
            }
            return new Submission(existing.snapshot(), true);
        }
        if (activePlanId != null) {
            PlanRun active = runs.get(activePlanId);
            if (active != null && !active.status.terminal()) {
                throw new PlanBusyException("Another native plan owns the CMA controller lease: " + activePlanId);
            }
        }
        validate(definition);
        PlanRun run = new PlanRun(planId, definition, boundedSignature);
        run.authorized = authorized;
        runs.put(planId, run);
        activePlanId = planId;
        trimRuns();
        run.publish("plan.accepted", Map.of(
                "name", definition.name(),
                "steps", definition.steps().size(),
                "cleanupSteps", definition.cleanup().size()
        ));
        try {
            run.cmaRequestId = gateway.submit("bridge-plan:" + planId, new PlanEditionAction(run));
        } catch (RuntimeException exception) {
            run.terminal(PlanStatus.FAILED, "Unable to queue native plan: " + exception);
            releaseLease(run);
            throw exception;
        }
        run.changed();
        return new Submission(run.snapshot(), false);
    }

    public synchronized Optional<Snapshot> snapshot(UUID planId) {
        reconcileActive();
        PlanRun run = runs.get(planId);
        return run == null ? Optional.empty() : Optional.of(run.snapshot());
    }

    public Optional<Snapshot> awaitSnapshot(UUID planId, long waitMillis) {
        PlanRun run;
        synchronized (this) {
            reconcileActive();
            run = runs.get(planId);
        }
        return run == null ? Optional.empty() : Optional.of(run.awaitTerminal(waitMillis));
    }

    public Optional<PlanEventLog.EventBatch> events(UUID planId, long after, int limit, long waitMillis) {
        PlanRun run;
        synchronized (this) {
            reconcileActive();
            run = runs.get(planId);
        }
        return run == null ? Optional.empty() : Optional.of(run.events.awaitAfter(after, limit, waitMillis));
    }

    public synchronized List<Snapshot> recent(int limit) {
        reconcileActive();
        int bounded = Math.max(1, Math.min(256, limit));
        List<PlanRun> values = new ArrayList<>(runs.values());
        List<Snapshot> result = new ArrayList<>();
        for (int index = values.size() - 1; index >= 0 && result.size() < bounded; index--) {
            result.add(values.get(index).snapshot());
        }
        return Collections.unmodifiableList(result);
    }

    public synchronized boolean cancel(UUID planId) {
        PlanRun run = runs.get(planId);
        if (run == null || run.status.terminal()) {
            return false;
        }
        boolean accepted = run.cmaRequestId != null && gateway.cancel(run.cmaRequestId);
        if (run.status.terminal()) return false;
        if (run.startedAt == null && gateway.result(run.cmaRequestId)
                .map(result -> result.status() == com.hoyin1600p.cma.api.ActionStatus.CANCELLED).orElse(false)) {
            run.terminal(PlanStatus.CANCELLED, "Cancelled before execution; no cleanup was needed");
            releaseLease(run);
        } else {
            run.cancelRequested = true;
            run.status = PlanStatus.CANCELLING;
            run.publish("plan.cancelling", Map.of("accepted", accepted, "cleanupComplete", false));
        }
        return true;
    }

    public synchronized int cancelActive() {
        if (activePlanId == null) {
            return 0;
        }
        return cancel(activePlanId) ? 1 : 0;
    }

    public synchronized boolean hasActivePlan() {
        reconcileActive();
        return activePlanId != null;
    }

    private void reconcileActive() {
        PlanRun run = activePlanId == null ? null : runs.get(activePlanId);
        if (run == null || run.cmaRequestId == null || run.status.terminal()) return;
        gateway.result(run.cmaRequestId).ifPresent(result -> {
            if (result.status() == com.hoyin1600p.cma.api.ActionStatus.CANCELLED
                    || result.status() == com.hoyin1600p.cma.api.ActionStatus.FAILED) {
                run.terminal(result.status() == com.hoyin1600p.cma.api.ActionStatus.CANCELLED
                        ? PlanStatus.CANCELLED : PlanStatus.NEEDS_ATTENTION, result.message());
                releaseLease(run);
            }
        });
    }

    public synchronized Map<String, Object> capabilities() {
        reconcileActive();
        return Map.of(
                "nativePlanExecution", true,
                "schemaVersion", PlanDefinition.CURRENT_SCHEMA_VERSION,
                "maxSteps", PlanDefinition.MAX_STEPS,
                "activePlanId", activePlanId == null ? "" : activePlanId.toString(),
                "retainedRuns", runs.size(),
                "verificationTypes", List.of("action.success", "player.alive", "player.position",
                        "dimension", "screen", "inventory.count", "crosshair.block", "variable", "result.field")
        );
    }

    private void validate(PlanDefinition definition) {
        for (PlanDefinition.Step step : allSteps(definition)) {
            PlanVerifier.validate(step.verify());
            PlanVerifier.validate(step.when());
            if (Set.of("client.quit", "client.disconnect").contains(step.action())) {
                throw new IllegalArgumentException(step.action() + " must be submitted as a standalone action");
            }
            if (!catalog.actionNames().contains(step.action())) {
                throw new IllegalArgumentException("Unknown action in plan step " + step.id() + ": " + step.action());
            }
            if (step.retry().maxAttempts() > 1 && !readOnlyActions.contains(step.action())
                    && !step.retry().allowMutating()) {
                throw new IllegalArgumentException("Mutating step " + step.id()
                        + " requires retry.allowMutating=true before it may retry");
            }
            if (!containsVariable(step.arguments())) {
                try {
                    catalog.create(step.action(), step.arguments());
                } catch (IllegalArgumentException exception) {
                    throw exception;
                } catch (RuntimeException exception) {
                    throw new IllegalArgumentException("Invalid arguments in plan step " + step.id()
                            + " (" + step.action() + "): " + exception.getMessage(), exception);
                }
            }
        }
    }

    private static List<PlanDefinition.Step> allSteps(PlanDefinition definition) {
        List<PlanDefinition.Step> steps = new ArrayList<>(definition.steps());
        steps.addAll(definition.cleanup());
        return steps;
    }

    private static boolean containsVariable(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return false;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            return element.getAsString().contains("${");
        }
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                if (containsVariable(child)) {
                    return true;
                }
            }
        }
        if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                if (containsVariable(entry.getValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private synchronized void releaseLease(PlanRun run) {
        if (run.id.equals(activePlanId)) {
            activePlanId = null;
        }
    }

    private synchronized void trimRuns() {
        while (runs.size() > MAX_RETAINED_RUNS) {
            UUID removable = null;
            for (Map.Entry<UUID, PlanRun> entry : runs.entrySet()) {
                if (entry.getValue().status.terminal() && !entry.getKey().equals(activePlanId)) {
                    removable = entry.getKey();
                    break;
                }
            }
            if (removable == null) {
                return;
            }
            runs.remove(removable);
        }
    }

    private final class PlanEditionAction implements EditionAction {
        private final PlanRun run;

        private PlanEditionAction(PlanRun run) {
            this.run = run;
        }

        @Override
        public String type() {
            return "native_plan";
        }

        @Override
        public String describe() {
            return "Execute native plan " + run.definition.name();
        }

        @Override
        public ActionRun start(ActionContext context) {
            run.initializeJournal(context.screenshotDirectory().toAbsolutePath().normalize().getParent().resolve("plans"));
            return new PlanExecution(run);
        }
    }

    private final class PlanExecution implements ActionRun {
        private final PlanRun run;
        private final Map<String, JsonElement> variables = new LinkedHashMap<>();
        private boolean cleanup;
        private int index;
        private int failures;
        private int attempt;
        private int stepTicks;
        private int lastHeartbeatTick;
        private int lastProgressTick;
        private int retryDelayTicks;
        private PlanDefinition.Step step;
        private ActionRun execution;
        private String progressFingerprint = "";
        private PlanStatus requestedTerminal = PlanStatus.SUCCEEDED;
        private String terminalMessage = "Plan completed";
        private boolean cancelling;
        private int cleanupTicks;

        private PlanExecution(PlanRun run) {
            this.run = run;
            run.definition.variables().entrySet().forEach(entry -> variables.put(entry.getKey(), entry.getValue().deepCopy()));
            run.startedAt = Instant.now();
            run.status = PlanStatus.RUNNING;
            run.publish("plan.started", Map.of("name", run.definition.name()));
        }

        @Override
        public ActionOutcome tick(ActionContext context) {
            try {
                if ((run.cancelRequested || !run.authorized.getAsBoolean()) && !cancelling) cancel(context);
                if (cleanup && ++cleanupTicks >= 1000) {
                    cancelCurrent(context);
                    failures++;
                    requestedTerminal = PlanStatus.NEEDS_ATTENTION;
                    terminalMessage = "Cleanup exceeded its safety deadline; cleanup is incomplete";
                    run.publish("cleanup.incomplete", Map.of("deadlineTicks", 1000));
                    return finish(context);
                }
                return tickInternal(context);
            } catch (RuntimeException exception) {
                cancelCurrent(context);
                context.heldKeys().releaseAll();
                BaritoneService.get().stopIfPresent();
                String reason = "Native plan engine failure: " + exception;
                run.publish("plan.engine_failure", Map.of("reason", bounded(reason, 768)));
                if (cleanup) {
                    failures++;
                    index++;
                    step = null;
                } else {
                    cleanup = true;
                    index = 0;
                }
                retryDelayTicks = 0;
                requestedTerminal = PlanStatus.NEEDS_ATTENTION;
                terminalMessage = reason;
                run.status = PlanStatus.CLEANING_UP;
                return null;
            }
        }

        private ActionOutcome tickInternal(ActionContext context) {
            if (retryDelayTicks > 0) {
                if (step != null && retryDelayTicks % step.monitor().heartbeatTicks() == 0) {
                    run.publish("step.heartbeat", Map.of(
                            "stepId", step.id(), "attempt", attempt,
                            "phase", "retry_delay", "remainingDelayTicks", retryDelayTicks));
                }
                retryDelayTicks--;
                if (retryDelayTicks == 0) {
                    startStep(context);
                }
                return null;
            }
            while (execution == null) {
                List<PlanDefinition.Step> phase = cleanup ? run.definition.cleanup() : run.definition.steps();
                if (index >= phase.size()) {
                    if (!cleanup) {
                        cleanup = true;
                        run.status = PlanStatus.CLEANING_UP;
                        index = 0;
                        if (requestedTerminal == PlanStatus.SUCCEEDED && failures > 0) {
                            requestedTerminal = PlanStatus.FAILED;
                            terminalMessage = "Plan completed with failed steps";
                        }
                        continue;
                    }
                    return finish(context);
                }
                step = phase.get(index);
                if (!conditionMatches(step.when(), context.minecraft(), variables)) {
                    run.currentStepId = step.id();
                    run.stepIndex = index;
                    run.publish("step.skipped", Map.of(
                            "stepId", step.id(), "action", step.action(), "reason", "when condition was false"));
                    index++;
                    step = null;
                    continue;
                }
                attempt = 1;
                startStep(context);
                if (retryDelayTicks > 0) {
                    return null;
                }
                if (execution == null) {
                    continue;
                }
            }

            stepTicks++;
            if (stepTicks - lastHeartbeatTick >= step.monitor().heartbeatTicks()) {
                lastHeartbeatTick = stepTicks;
                Map<String, Object> progress = progress(context.minecraft(), step);
                String fingerprint = GSON.toJson(progress);
                run.publish("step.heartbeat", Map.of(
                        "stepId", step.id(), "attempt", attempt, "elapsedTicks", stepTicks,
                        "deadlineTicks", step.monitor().deadlineTicks(),
                        "ticksSinceProgress", stepTicks - lastProgressTick));
                if (!fingerprint.equals(progressFingerprint)) {
                    progressFingerprint = fingerprint;
                    lastProgressTick = stepTicks;
                    run.publish("step.progress", Map.of(
                            "stepId", step.id(), "attempt", attempt, "progress", progress));
                }
            }
            if (stepTicks > step.monitor().deadlineTicks()) {
                return failStep(context, "Step deadline exceeded", true);
            }
            if (step.monitor().noProgressTicks() > 0
                    && stepTicks - lastProgressTick >= step.monitor().noProgressTicks()) {
                return failStep(context, "Step made no observable progress", true);
            }

            ActionOutcome outcome;
            try {
                if (!readOnlyActions.contains(step.action()) && !run.authorized.getAsBoolean()) {
                    return failStep(context, "Bridge authorization was revoked", false);
                }
                outcome = execution.tick(context);
            } catch (Exception exception) {
                outcome = ActionOutcome.failure(exception.toString());
            }
            if (outcome == null) {
                return null;
            }
            if (!outcome.success()) {
                return failStep(context, outcome.message(), false);
            }
            Map<String, Object> result = outcomeMap(outcome);
            PlanVerifier.Verification verification = PlanVerifier.verify(
                    step.verify(), context.minecraft(), result, variables);
            if (!verification.success()) {
                return failStep(context, verification.message() + ": " + verification.data(), false);
            }
            saveVariables(step.save(), result);
            run.publish("step.succeeded", Map.of(
                    "stepId", step.id(), "action", step.action(), "attempt", attempt,
                    "elapsedTicks", stepTicks, "verification", verification.data(),
                    "result", compactOutcome(result)));
            execution = null;
            step = null;
            index++;
            return null;
        }

        @Override
        public void cancel(ActionContext context) {
            if (run.status.terminal() || cancelling) return;
            cancelling = true;
            cancelCurrent(context);
            context.heldKeys().releaseAll();
            BaritoneService.get().stopIfPresent();
            if (!cleanup) index = 0;
            else if (step != null) index++; // Do not restart a partially executed cleanup mutation.
            cleanup = true;
            step = null;
            retryDelayTicks = 0;
            requestedTerminal = PlanStatus.CANCELLED;
            terminalMessage = "Plan cancelled after declared cleanup";
            run.status = PlanStatus.CLEANING_UP;
            run.publish("plan.cleaning_up", Map.of("cleanupComplete", false));
        }

        @Override
        public boolean managesTimeout() {
            return true;
        }

        @Override
        public ActionOutcome cancellationTick(ActionContext context) {
            return run.status.terminal() ? ActionOutcome.success("Plan is terminal") : tick(context);
        }

        private void startStep(ActionContext context) {
            run.currentStepId = step.id();
            run.stepIndex = index;
            run.attempt = attempt;
            run.changed();
            stepTicks = 0;
            lastHeartbeatTick = 0;
            lastProgressTick = 0;
            progressFingerprint = GSON.toJson(progress(context.minecraft(), step));
            try {
                JsonObject arguments = resolveObject(step.arguments(), variables);
                run.publish("step.attempt", Map.of(
                        "stepId", step.id(), "action", step.action(), "attempt", attempt,
                        "cleanup", cleanup));
                EditionAction action = catalog.create(step.action(), arguments);
                if (!readOnlyActions.contains(step.action()) && !run.authorized.getAsBoolean()) {
                    throw new IllegalStateException("Bridge authorization was revoked");
                }
                execution = Objects.requireNonNull(action.start(context), "Action returned no run");
                run.publish("step.started", Map.of(
                        "stepId", step.id(), "label", step.label(), "action", step.action(),
                        "attempt", attempt, "cleanup", cleanup,
                        "deadlineTicks", step.monitor().deadlineTicks(),
                        "noProgressTicks", step.monitor().noProgressTicks()));
            } catch (Exception exception) {
                failStep(context, exception.toString(), false);
            }
        }

        private ActionOutcome failStep(ActionContext context, String reason, boolean stalled) {
            cancelCurrent(context);
            recover(context, step);
            run.publish(stalled ? "step.stalled" : "step.failed", Map.of(
                    "stepId", step.id(), "action", step.action(), "attempt", attempt,
                    "elapsedTicks", stepTicks, "reason", bounded(reason, 768)));
            if (attempt < step.retry().maxAttempts()) {
                attempt++;
                retryDelayTicks = step.retry().delayTicks();
                run.attempt = attempt;
                run.publish("step.retrying", Map.of(
                        "stepId", step.id(), "nextAttempt", attempt,
                        "delayTicks", retryDelayTicks, "reason", bounded(reason, 512)));
                if (retryDelayTicks == 0) {
                    startStep(context);
                }
                return null;
            }
            failures++;
            if (cleanup || "continue".equals(step.onFailure())) {
                execution = null;
                step = null;
                index++;
                return null;
            }
            requestedTerminal = "attention".equals(step.onFailure()) || stalled
                    ? PlanStatus.NEEDS_ATTENTION : PlanStatus.FAILED;
            terminalMessage = reason;
            cleanup = true;
            index = 0;
            execution = null;
            step = null;
            return null;
        }

        private ActionOutcome finish(ActionContext context) {
            context.heldKeys().releaseAll();
            if (requestedTerminal == PlanStatus.SUCCEEDED && failures > 0) {
                requestedTerminal = PlanStatus.FAILED;
            }
            if (cancelling && failures > 0) {
                requestedTerminal = PlanStatus.NEEDS_ATTENTION;
                terminalMessage = "Cancelled, but one or more steps or cleanup operations failed; inspect the journal";
            }
            run.terminal(requestedTerminal, terminalMessage);
            releaseLease(run);
            Map<String, Object> data = Map.of(
                    "planId", run.id.toString(),
                    "status", requestedTerminal.name(),
                    "failures", failures,
                    "journalPath", run.journalPath());
            return new ActionOutcome(requestedTerminal == PlanStatus.SUCCEEDED,
                    terminalMessage, data);
        }

        private void cancelCurrent(ActionContext context) {
            if (execution != null) {
                try {
                    execution.cancel(context);
                } catch (RuntimeException exception) {
                    failures++;
                    run.publish("cleanup.failed", Map.of("reason", bounded(exception.toString(), 512)));
                }
            }
            execution = null;
        }

        private void recover(ActionContext context, PlanDefinition.Step failedStep) {
            context.heldKeys().releaseAll();
            if (failedStep != null && (failedStep.action().startsWith("baritone.")
                    || failedStep.action().startsWith("world.walk")
                    || failedStep.action().startsWith("world.harvest")
                    || failedStep.action().startsWith("world.checkpoint.return"))) {
                BaritoneService.get().stopIfPresent();
            }
        }

        private void saveVariables(JsonObject save, Map<String, Object> result) {
            for (Map.Entry<String, JsonElement> entry : save.entrySet()) {
                if (!entry.getKey().matches("[A-Za-z_][A-Za-z0-9_.-]{0,63}")
                        || !entry.getValue().isJsonPrimitive()) {
                    continue;
                }
                Object value = PlanVerifier.valueAt(result, entry.getValue().getAsString());
                if (value != null) {
                    variables.put(entry.getKey(), GSON.toJsonTree(value));
                    run.saveOutput(entry.getKey(), variables.get(entry.getKey()));
                }
            }
        }
    }

    private static boolean conditionMatches(JsonObject when, Minecraft minecraft,
                                            Map<String, JsonElement> variables) {
        if (when == null || when.size() == 0) {
            return true;
        }
        return PlanVerifier.verify(when, minecraft, Collections.emptyMap(), variables).success();
    }

    static JsonObject resolveObject(JsonObject source, Map<String, JsonElement> variables) {
        return resolve(source, variables).getAsJsonObject();
    }

    private static JsonElement resolve(JsonElement source, Map<String, JsonElement> variables) {
        if (source == null || source.isJsonNull()) {
            return source;
        }
        if (source.isJsonObject()) {
            JsonObject result = new JsonObject();
            source.getAsJsonObject().entrySet().forEach(entry ->
                    result.add(entry.getKey(), resolve(entry.getValue(), variables)));
            return result;
        }
        if (source.isJsonArray()) {
            JsonArray result = new JsonArray();
            source.getAsJsonArray().forEach(value -> result.add(resolve(value, variables)));
            return result;
        }
        if (source.isJsonPrimitive() && source.getAsJsonPrimitive().isString()) {
            String text = source.getAsString();
            if (text.matches("\\$\\{[A-Za-z_][A-Za-z0-9_.-]{0,63}}")) {
                JsonElement variable = variables.get(text.substring(2, text.length() - 1));
                if (variable == null) {
                    throw new IllegalArgumentException("Unknown plan variable " + text);
                }
                return variable.deepCopy();
            }
            for (Map.Entry<String, JsonElement> entry : variables.entrySet()) {
                if (entry.getValue().isJsonPrimitive()) {
                    text = text.replace("${" + entry.getKey() + "}", entry.getValue().getAsString());
                }
            }
            return new JsonPrimitive(text);
        }
        return source.deepCopy();
    }

    private static Map<String, Object> outcomeMap(ActionOutcome outcome) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", outcome.success());
        result.put("message", bounded(outcome.message(), 512));
        result.put("data", outcome.data());
        return result;
    }

    static Map<String, Object> compactOutcome(Map<String, Object> outcome) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", outcome.getOrDefault("success", false));
        result.put("message", outcome.getOrDefault("message", ""));
        Object rawData = outcome.get("data");
        Map<?, ?> data = rawData instanceof Map<?, ?> map ? map : Collections.emptyMap();
        result.put("dataKeys", data.keySet().stream().map(String::valueOf).sorted().toList());
        return result;
    }

    private static Map<String, Object> progress(Minecraft minecraft, PlanDefinition.Step step) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("screen", ClientCompat.screen(minecraft) == null ? "none" : ClientCompat.screen(minecraft).getClass().getSimpleName());
        if (minecraft.player != null) {
            result.put("x", rounded(minecraft.player.getX(), 4.0D));
            result.put("y", rounded(minecraft.player.getY(), 4.0D));
            result.put("z", rounded(minecraft.player.getZ(), 4.0D));
            result.put("yaw", rounded(minecraft.player.getYRot(), 2.0D));
            result.put("pitch", rounded(minecraft.player.getXRot(), 2.0D));
            result.put("selectedSlot", minecraft.player.getInventory().getSelectedSlot());
            if (step.arguments().has("x") && step.arguments().has("y") && step.arguments().has("z")) {
                try {
                    double x = step.arguments().get("x").getAsDouble();
                    double y = step.arguments().get("y").getAsDouble();
                    double z = step.arguments().get("z").getAsDouble();
                    result.put("targetDistance", rounded(Math.sqrt(minecraft.player.distanceToSqr(x, y, z)), 4.0D));
                } catch (RuntimeException ignored) {
                    // Variable-backed targets are resolved when the action starts.
                }
            }
        }
        if (minecraft.hitResult instanceof BlockHitResult hit) {
            BlockPos pos = hit.getBlockPos();
            result.put("crosshairBlock", pos.getX() + "," + pos.getY() + "," + pos.getZ());
        }
        return result;
    }

    private static double rounded(double value, double scale) {
        return Math.rint(value * scale) / scale;
    }

    private static String bounded(String value, int maximum) {
        String safe = value == null ? "" : value;
        return safe.length() <= maximum ? safe : safe.substring(0, maximum);
    }

    private final class PlanRun {
        private final UUID id;
        private final PlanDefinition definition;
        private final String signature;
        private Path journalDirectory;
        private volatile boolean journalReady;
        private final List<String> pendingJournal = new ArrayList<>();
        private final PlanEventLog events = new PlanEventLog(4096);
        private final Instant acceptedAt = Instant.now();
        private volatile PlanStatus status = PlanStatus.ACCEPTED;
        private volatile boolean cancelRequested;
        private java.util.function.BooleanSupplier authorized = () -> true;
        private volatile UUID cmaRequestId;
        private volatile Instant startedAt;
        private Instant updatedAt = acceptedAt;
        private Instant finishedAt;
        private String currentStepId = "";
        private int stepIndex = -1;
        private int attempt;
        private String message = "Plan accepted";
        /** Values captured by step {@code save} rules, returned so a plan can report what it observed. */
        private final Map<String, JsonElement> outputs = new LinkedHashMap<>();
        private int outputChars;

        private synchronized void saveOutput(String name, JsonElement value) {
            String json = GSON.toJson(value);
            JsonElement oldValue = outputs.get(name);
            int oldChars = oldValue == null ? 0 : GSON.toJson(oldValue).length();
            if (outputChars - oldChars + json.length() > MAX_OUTPUT_CHARS) {
                publish("plan.output_truncated", Map.of("name", name, "maximumChars", MAX_OUTPUT_CHARS));
                return;
            }
            JsonElement previous = outputs.put(name, value.deepCopy());
            outputChars += json.length() - (previous == null ? 0 : GSON.toJson(previous).length());
        }

        private PlanRun(UUID id, PlanDefinition definition, String signature) {
            this.id = id;
            this.definition = definition;
            this.signature = signature;
        }

        private synchronized void initializeJournal(Path root) {
            journalDirectory = root.resolve(id.toString());
            String definitionJson = GSON.toJson(definition);
            List<String> acceptedEvents = List.copyOf(pendingJournal);
            pendingJournal.clear();
            writeJournal(() -> {
                Files.createDirectories(journalDirectory);
                Files.writeString(journalDirectory.resolve("plan.json"), definitionJson,
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
                for (String line : acceptedEvents) {
                    Files.writeString(journalDirectory.resolve("events.jsonl"), line,
                            StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                }
                journalReady = true;
            }, "Unable to initialize CMA plan journal: ");
        }

        private String journalPath() {
            return journalDirectory == null ? "" : journalDirectory.toString();
        }

        private synchronized void publish(String type, Map<String, ?> data) {
            PlanEventLog.PlanEvent event = events.publish(type, data);
            updatedAt = Instant.now();
            Map<String, Object> global = new LinkedHashMap<>();
            global.put("planId", id.toString());
            global.put("planSequence", event.sequence());
            global.putAll(event.data());
            bridgeEvents.publish(type, global);
            String line = GSON.toJson(event) + System.lineSeparator();
            if (journalDirectory == null) {
                pendingJournal.add(line);
                notifyAll();
                return;
            }
            writeJournal(() -> {
                if (journalReady) Files.writeString(journalDirectory.resolve("events.jsonl"), line,
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }, "Unable to append CMA plan journal: ");
            notifyAll();
        }

        private void writeJournal(JournalWrite write, String failurePrefix) {
            JOURNAL_WRITER.execute(() -> {
                try {
                    write.run();
                } catch (IOException exception) {
                    LOGGER.warn(failurePrefix, exception);
                }
            });
        }

        private synchronized void terminal(PlanStatus terminalStatus, String terminalMessage) {
            if (status.terminal()) {
                return;
            }
            status = terminalStatus;
            message = bounded(terminalMessage, 768);
            finishedAt = Instant.now();
            publish("plan." + terminalStatus.name().toLowerCase(Locale.ROOT), Map.of(
                    "status", terminalStatus.name(), "message", message,
                    "currentStepId", currentStepId, "stepIndex", stepIndex, "attempt", attempt));
            if (journalDirectory == null) return;
            String summary = GSON.toJson(snapshot());
            writeJournal(() -> {
                if (journalReady) Files.writeString(journalDirectory.resolve("summary.json"), summary,
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            }, "Unable to write CMA plan summary: ");
        }

        private synchronized Snapshot snapshot() {
            JsonObject variables = new JsonObject();
            outputs.forEach((name, value) -> variables.add(name, value.deepCopy()));
            return new Snapshot(id, definition.name(), status, cmaRequestId, currentStepId, stepIndex,
                    definition.steps().size(), attempt, message, acceptedAt.toString(), instant(startedAt),
                    updatedAt.toString(), instant(finishedAt), events.latestSequence(), journalPath(),
                    variables);
        }

        private synchronized Snapshot awaitTerminal(long waitMillis) {
            if (waitMillis < 0 || waitMillis > 60000) {
                throw new IllegalArgumentException("waitMillis must be between 0 and 60000");
            }
            long deadline = System.nanoTime() + waitMillis * 1_000_000L;
            while (!status.terminal() && waitMillis > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    wait(Math.max(1L, remaining / 1_000_000L));
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return snapshot();
        }

        private synchronized void changed() {
            updatedAt = Instant.now();
            notifyAll();
        }
    }

    private static String instant(Instant value) {
        return value == null ? "" : value.toString();
    }

    @FunctionalInterface
    private interface JournalWrite {
        void run() throws IOException;
    }

    public record Snapshot(UUID planId, String name, PlanStatus status, UUID cmaRequestId,
                           String currentStepId, int stepIndex, int totalSteps, int attempt,
                           String message, String acceptedAt, String startedAt, String updatedAt,
                           String finishedAt, long latestEventSequence, String journalPath,
                           JsonObject variables) {
    }

    public record Submission(Snapshot snapshot, boolean idempotentReplay) {
    }

    public static final class PlanConflictException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        public PlanConflictException(String message) {
            super(message);
        }
    }

    public static final class PlanBusyException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        public PlanBusyException(String message) {
            super(message);
        }
    }
}
