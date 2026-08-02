package com.hoyin1600p.cma.diagnostic;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class DiagnosticActions {
    private DiagnosticActions() {
    }

    public static ControlAction snapshot() {
        return afterOpenGlCapture("diagnostics_snapshot", "Capture comprehensive client diagnostics", context ->
                ActionOutcome.success("Captured client diagnostics",
                        CodexMinecraftAugment.diagnostics().snapshot(context.minecraft())));
    }

    public static ControlAction bundle(String name) {
        return new ControlAction() {
            @Override
            public String type() {
                return "diagnostics_bundle";
            }

            @Override
            public String describe() {
                return "Write diagnostic bundle " + name;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                long sequence = CodexMinecraftAugment.diagnostics().openGlCaptureSequence();
                CodexMinecraftAugment.diagnostics().requestOpenGlCapture();
                return new ActionExecution() {
                    private CompletableFuture<Path> future;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        if (CodexMinecraftAugment.diagnostics().openGlCaptureSequence() <= sequence) {
                            return null;
                        }
                        if (future == null) {
                            future = CodexMinecraftAugment.diagnostics().writeBundleAsync(tickContext.minecraft(), name);
                            return null;
                        }
                        if (!future.isDone()) {
                            return null;
                        }
                        try {
                            Path path = future.join();
                            return ActionOutcome.success("Wrote diagnostic bundle", Map.of("path", path.toString()));
                        } catch (CompletionException exception) {
                            return ActionOutcome.failure("Unable to write diagnostic bundle: " + exception.getCause());
                        }
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        if (future != null) {
                            future.cancel(true);
                        }
                    }
                };
            }
        };
    }

    public static ControlAction marker(String message) {
        return immediate("diagnostics_marker", "Write diagnostic marker", context -> {
            CodexMinecraftAugment.diagnostics().marker(message);
            return ActionOutcome.success("Wrote diagnostic marker", Map.of("message", message));
        });
    }

    public static ControlAction threadDump() {
        return immediate("diagnostics_threads", "Capture JVM thread dump", context ->
                ActionOutcome.success("Captured JVM thread dump",
                        Map.of("threads", CodexMinecraftAugment.diagnostics().threadDump())));
    }

    public static ControlAction renderStatus() {
        return immediate("render_status", "Inspect Oculus and Distant Horizons", context ->
                ActionOutcome.success("Captured render-stack status",
                        CodexMinecraftAugment.diagnostics().renderStack().status()));
    }

    public static ControlAction setShaders(boolean enabled) {
        return immediate("shader_set", "Set shaders enabled=" + enabled, context ->
                ActionOutcome.success("Updated shader state",
                        CodexMinecraftAugment.diagnostics().renderStack().setShadersEnabled(enabled)));
    }

    public static ControlAction reloadShaders() {
        return immediate("shader_reload", "Reload the active shader pack", context ->
                ActionOutcome.success("Reloaded shaders",
                        CodexMinecraftAugment.diagnostics().renderStack().reloadShaders()));
    }

    public static ControlAction selectShaderPack(String pack) {
        return immediate("shader_select", "Select shader pack " + pack, context ->
                ActionOutcome.success("Selected shader pack",
                        CodexMinecraftAugment.diagnostics().renderStack().selectShaderPack(pack)));
    }

    public static ControlAction setShaderOption(String option, String value) {
        return immediate("shader_option", "Set shader option " + option, context ->
                ActionOutcome.success("Updated shader option",
                        CodexMinecraftAugment.diagnostics().renderStack().setShaderOption(option, value)));
    }

    public static ControlAction setDistantHorizons(boolean enabled) {
        return immediate("dh_set", "Set Distant Horizons enabled=" + enabled, context ->
                ActionOutcome.success("Updated Distant Horizons state",
                        CodexMinecraftAugment.diagnostics().renderStack().setDistantHorizonsEnabled(enabled)));
    }

    public static ControlAction rebuildDistantHorizons(int radius) {
        return immediate("dh_rebuild", "Rebuild Distant Horizons within " + radius + " chunks", context ->
                ActionOutcome.success("Queued Distant Horizons rebuild",
                        CodexMinecraftAugment.diagnostics().renderStack().rebuildDistantHorizons(radius)));
    }

    public static ControlAction setInputTrace(boolean enabled) {
        return immediate("input_trace", "Set input tracing enabled=" + enabled, context -> {
            CodexMinecraftAugment.diagnostics().inputTrace().setEnabled(enabled);
            return ActionOutcome.success("Updated input tracing", Map.of("enabled", enabled));
        });
    }

    public static ControlAction inputBindings(int key, int scanCode) {
        return immediate("input_bindings", "Inspect bindings for key " + key, context ->
                ActionOutcome.success("Captured matching key bindings",
                        CodexMinecraftAugment.diagnostics().inputTrace().bindingReport(key, scanCode)));
    }

    public static ControlAction inputRecent(int limit) {
        return immediate("input_recent", "Read recent input events", context ->
                ActionOutcome.success("Captured recent input events", Map.of(
                        "enabled", CodexMinecraftAugment.diagnostics().inputTrace().isEnabled(),
                        "events", CodexMinecraftAugment.diagnostics().inputTrace().recent(limit)
                )));
    }

    public static ControlAction inputConflicts() {
        return immediate("input_conflicts", "Inspect conflicting key bindings", context ->
                ActionOutcome.success("Captured conflicting key bindings", Map.of(
                        "conflicts", CodexMinecraftAugment.diagnostics().inputTrace().conflicts()
                )));
    }

    public static ControlAction inputCatalog() {
        return immediate("input_catalog", "Inspect every current key mapping", context -> {
            var bindings = CodexMinecraftAugment.diagnostics().inputTrace().catalog();
            return ActionOutcome.success("Captured current key mapping catalog", Map.of(
                    "count", bindings.size(),
                    "bindings", bindings
            ));
        });
    }

    private static ControlAction immediate(String type, String description, Operation operation) {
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
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    private static ControlAction afterOpenGlCapture(String type, String description, Operation operation) {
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
                long sequence = CodexMinecraftAugment.diagnostics().openGlCaptureSequence();
                CodexMinecraftAugment.diagnostics().requestOpenGlCapture();
                return tickContext -> {
                    if (CodexMinecraftAugment.diagnostics().openGlCaptureSequence() <= sequence) {
                        return null;
                    }
                    return operation.run(tickContext);
                };
            }
        };
    }

    @FunctionalInterface
    private interface Operation {
        ActionOutcome run(ControlContext context) throws Exception;
    }
}
