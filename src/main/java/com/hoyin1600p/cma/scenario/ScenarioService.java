package com.hoyin1600p.cma.scenario;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class ScenarioService {
    private static final String EXAMPLE = """
            {
              "schemaVersion": 1,
              "name": "render-lifecycle-smoke-test",
              "stopOnFailure": true,
              "restoreState": true,
              "steps": [
                {"action":"wait.world", "args":{"timeoutTicks":1200}},
                {"action":"diagnostics.marker", "args":{"message":"render lifecycle test start"}},
                {"action":"render.status"},
                {"action":"shader.set", "args":{"enabled":true}},
                {"action":"wait.stable_frames", "args":{"maximumMilliseconds":50.0,"consecutiveFrames":20,"timeoutTicks":1200}},
                {"action":"observe.capture", "args":{"reason":"shaders_on"}},
                {"action":"shader.set", "args":{"enabled":false}},
                {"action":"wait", "args":{"ticks":40}},
                {"action":"observe.capture", "args":{"reason":"shaders_off"}},
                {"action":"assert.not_frozen"},
                {"action":"diagnostics.bundle", "args":{"name":"render-lifecycle"}}
              ],
              "cleanup": [
                {"action":"key.release_all"},
                {"action":"diagnostics.marker", "args":{"message":"render lifecycle test cleanup"}}
              ]
            }
            """;

    private final ActionCatalog catalog = new ActionCatalog();

    public ActionCatalog catalog() {
        return catalog;
    }

    public void initialize(Minecraft minecraft) {
        try {
            Path directory = directory(minecraft);
            Files.createDirectories(directory);
            Path example = directory.resolve("render-lifecycle-example.json");
            if (!Files.exists(example)) {
                Files.writeString(example, EXAMPLE, StandardCharsets.UTF_8);
            }
        } catch (IOException exception) {
            CodexMinecraftAugment.diagnostics().marker("Unable to create CMA scenario example: " + exception);
        }
    }

    public List<String> list(Minecraft minecraft) throws IOException {
        Path directory = directory(minecraft);
        if (!Files.isDirectory(directory)) {
            return Collections.emptyList();
        }
        try (var paths = Files.list(directory)) {
            return paths.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }

    public ScenarioDefinition load(Minecraft minecraft, String requestedName) throws IOException {
        Path path = resolve(minecraft, requestedName);
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("Unknown CMA scenario: " + path.getFileName());
        }
        if (Files.size(path) > 1_000_000L) {
            throw new IllegalArgumentException("Scenario exceeds the 1 MB limit");
        }
        return ScenarioDefinition.parse(Files.readString(path, StandardCharsets.UTF_8));
    }

    public ControlAction run(Minecraft minecraft, String requestedName) throws IOException {
        ScenarioDefinition definition = load(minecraft, requestedName);
        return new ScenarioControlAction(definition);
    }

    public Map<String, Object> validate(Minecraft minecraft, String requestedName) throws IOException {
        ScenarioDefinition definition = load(minecraft, requestedName);
        List<String> actions = new ArrayList<>();
        for (ScenarioDefinition.Step step : definition.steps()) {
            catalog.create(step.action(), step.arguments());
            actions.add(step.action());
        }
        for (ScenarioDefinition.Step step : definition.cleanup()) {
            catalog.create(step.action(), step.arguments());
            actions.add("cleanup:" + step.action());
        }
        return Map.of(
                "name", definition.name(),
                "steps", definition.steps().size(),
                "cleanupSteps", definition.cleanup().size(),
                "restoreState", definition.restoreState(),
                "actions", actions
        );
    }

    private static Path directory(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().toAbsolutePath().normalize().resolve("config/cma/scenarios");
    }

    private static Path resolve(Minecraft minecraft, String requestedName) {
        if (requestedName == null || !requestedName.matches("[A-Za-z0-9._-]{1,160}")) {
            throw new IllegalArgumentException("Scenario filename contains unsupported characters");
        }
        String filename = requestedName.toLowerCase(Locale.ROOT).endsWith(".json")
                ? requestedName
                : requestedName + ".json";
        Path directory = directory(minecraft);
        Path path = directory.resolve(filename).normalize();
        if (!path.startsWith(directory)) {
            throw new IllegalArgumentException("Scenario path escapes the CMA scenario directory");
        }
        return path;
    }

    private final class ScenarioControlAction implements ControlAction {
        private final ScenarioDefinition definition;

        private ScenarioControlAction(ScenarioDefinition definition) {
            this.definition = definition;
        }

        @Override
        public String type() {
            return "scenario";
        }

        @Override
        public String describe() {
            return "Run scenario " + definition.name();
        }

        @Override
        public ActionExecution start(ControlContext context) {
            return new ScenarioExecution(definition, ScenarioState.capture(context));
        }
    }

    private final class ScenarioExecution implements ActionExecution {
        private final ScenarioDefinition definition;
        private final ScenarioState initialState;
        private final List<Map<String, Object>> results = new ArrayList<>();
        private boolean cleanup;
        private boolean aborted;
        private int index;
        private int failures;
        private ActionExecution currentExecution;
        private ScenarioDefinition.Step currentStep;

        private ScenarioExecution(ScenarioDefinition definition, ScenarioState initialState) {
            this.definition = definition;
            this.initialState = initialState;
            CodexMinecraftAugment.diagnostics().marker("Scenario " + definition.name() + " started");
        }

        @Override
        public ActionOutcome tick(ControlContext context) throws Exception {
            while (currentExecution == null) {
                List<ScenarioDefinition.Step> phase = cleanup ? definition.cleanup() : definition.steps();
                if (index >= phase.size() || (!cleanup && aborted)) {
                    if (!cleanup) {
                        cleanup = true;
                        index = 0;
                        continue;
                    }
                    return finish(context);
                }
                currentStep = phase.get(index++);
                long started = System.nanoTime();
                try {
                    ControlAction action = catalog.create(currentStep.action(), currentStep.arguments());
                    currentExecution = action.start(context);
                    results.add(stepRecord(currentStep, cleanup, "RUNNING", "", started, null));
                } catch (Exception exception) {
                    failures++;
                    results.add(stepRecord(currentStep, cleanup, "FAILED", exception.toString(), started, null));
                    currentExecution = null;
                    if (!cleanup && definition.stopOnFailure() && !currentStep.continueOnFailure()) {
                        aborted = true;
                    }
                }
            }

            ActionOutcome outcome;
            try {
                outcome = currentExecution.tick(context);
            } catch (Exception exception) {
                try {
                    currentExecution.cancel(context);
                } catch (RuntimeException ignored) {
                    // Preserve the original step exception in the scenario result.
                }
                outcome = ActionOutcome.failure(exception.toString());
            }
            if (outcome == null) {
                return null;
            }
            int resultIndex = results.size() - 1;
            Map<String, Object> running = results.get(resultIndex);
            results.set(resultIndex, stepRecord(
                    currentStep,
                    cleanup,
                    outcome.success() ? "SUCCEEDED" : "FAILED",
                    outcome.message(),
                    (long) running.get("startedNanos"),
                    outcome.data()
            ));
            if (!outcome.success()) {
                failures++;
                if (!cleanup && definition.stopOnFailure() && !currentStep.continueOnFailure()) {
                    aborted = true;
                }
            }
            currentExecution = null;
            currentStep = null;
            return null;
        }

        @Override
        public void cancel(ControlContext context) {
            if (currentExecution != null) {
                try {
                    currentExecution.cancel(context);
                } catch (RuntimeException exception) {
                    CodexMinecraftAugment.diagnostics().marker(
                            "Scenario active-step cancellation failed: " + exception
                    );
                }
            }
            for (ScenarioDefinition.Step step : definition.cleanup()) {
                try {
                    ActionExecution cleanupExecution = catalog.create(step.action(), step.arguments()).start(context);
                    ActionOutcome outcome = cleanupExecution.tick(context);
                    if (outcome == null) {
                        cleanupExecution.cancel(context);
                    }
                } catch (Exception exception) {
                    CodexMinecraftAugment.diagnostics().marker(
                            "Scenario cancellation cleanup failed for " + step.action() + ": " + exception
                    );
                }
            }
            context.inputs().releaseAll();
            if (definition.restoreState()) {
                initialState.restore(context);
            }
            CodexMinecraftAugment.diagnostics().marker("Scenario " + definition.name() + " cancelled");
        }

        private ActionOutcome finish(ControlContext context) {
            List<String> restoreErrors = definition.restoreState()
                    ? initialState.restore(context)
                    : Collections.emptyList();
            context.inputs().releaseAll();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("name", definition.name());
            data.put("failures", failures);
            data.put("aborted", aborted);
            data.put("steps", results);
            data.put("restoreErrors", restoreErrors);
            CodexMinecraftAugment.diagnostics().marker("Scenario " + definition.name() + " finished with " + failures + " failure(s)");
            boolean success = failures == 0 && restoreErrors.isEmpty();
            return new ActionOutcome(success,
                    success ? "Scenario completed" : "Scenario completed with failures", data);
        }

        private Map<String, Object> stepRecord(
                ScenarioDefinition.Step step,
                boolean cleanup,
                String status,
                String message,
                long startedNanos,
                Map<String, Object> data
        ) {
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("label", step.label());
            record.put("action", step.action());
            record.put("cleanup", cleanup);
            record.put("status", status);
            record.put("message", message);
            record.put("startedNanos", startedNanos);
            if (!"RUNNING".equals(status)) {
                record.put("elapsedMilliseconds", (System.nanoTime() - startedNanos) / 1_000_000.0D);
            }
            if (data != null && !data.isEmpty()) {
                record.put("data", data);
            }
            return record;
        }
    }

    private record ScenarioState(
            Boolean shadersEnabled,
            Boolean distantHorizonsEnabled,
            Float yaw,
            Float pitch,
            boolean fullscreen,
            int windowWidth,
            int windowHeight,
            boolean hudHidden,
            int renderDistance
    ) {
        private static ScenarioState capture(ControlContext context) {
            Map<String, Object> shaders = CodexMinecraftAugment.diagnostics().renderStack().shaderStatus();
            Map<String, Object> dh = CodexMinecraftAugment.diagnostics().renderStack().distantHorizonsStatus();
            LocalPlayer player = context.minecraft().player;
            return new ScenarioState(
                    shaders.get("enabled") instanceof Boolean value ? value : null,
                    dh.get("renderingEnabled") instanceof Boolean value ? value : null,
                    player == null ? null : player.getYRot(),
                    player == null ? null : player.getXRot(),
                    context.minecraft().getWindow().isFullscreen(),
                    context.minecraft().getWindow().getWidth(),
                    context.minecraft().getWindow().getHeight(),
                    context.minecraft().options.hideGui,
                    context.minecraft().options.renderDistance
            );
        }

        private List<String> restore(ControlContext context) {
            List<String> errors = new ArrayList<>();
            try {
                if (shadersEnabled != null) {
                    Map<String, Object> status = CodexMinecraftAugment.diagnostics().renderStack().shaderStatus();
                    if (!shadersEnabled.equals(status.get("enabled"))) {
                        CodexMinecraftAugment.diagnostics().renderStack().setShadersEnabled(shadersEnabled);
                    }
                }
            } catch (Exception exception) {
                errors.add("shaders: " + exception);
            }
            try {
                if (distantHorizonsEnabled != null) {
                    Map<String, Object> status = CodexMinecraftAugment.diagnostics().renderStack().distantHorizonsStatus();
                    if (!distantHorizonsEnabled.equals(status.get("renderingEnabled"))) {
                        CodexMinecraftAugment.diagnostics().renderStack().setDistantHorizonsEnabled(distantHorizonsEnabled);
                    }
                }
            } catch (Exception exception) {
                errors.add("distantHorizons: " + exception);
            }
            LocalPlayer player = context.minecraft().player;
            if (player != null && yaw != null && pitch != null) {
                player.setYRot(yaw);
                player.setXRot(pitch);
                player.setYHeadRot(yaw);
            }
            try {
                if (context.minecraft().getWindow().isFullscreen() && !fullscreen) {
                    context.minecraft().getWindow().toggleFullScreen();
                }
                if (!fullscreen) {
                    GLFW.glfwSetWindowSize(context.minecraft().getWindow().getWindow(), windowWidth, windowHeight);
                }
                if (context.minecraft().getWindow().isFullscreen() != fullscreen) {
                    context.minecraft().getWindow().toggleFullScreen();
                }
            } catch (RuntimeException exception) {
                errors.add("window: " + exception);
            }
            context.minecraft().options.hideGui = hudHidden;
            if (context.minecraft().options.renderDistance != renderDistance) {
                context.minecraft().options.renderDistance = renderDistance;
                context.minecraft().options.save();
                context.minecraft().levelRenderer.allChanged();
            }
            return errors;
        }
    }
}
