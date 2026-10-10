package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.diagnostic.DiagnosticBundle;
import com.hoyin1600p.cma.edition.diagnostic.DiagnosticsService;
import com.hoyin1600p.cma.edition.runtime.EditionRuntimePaths;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Client diagnostics, render status and frame-stability waits. Tier-1 parity with the Forge line; registered from {@link ActionCatalog#standard()}. */
public final class DiagnosticActions {
    private static final ThreadPoolExecutor WRITER = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(1), runnable -> {
                Thread thread = new Thread(runnable, "cma-diagnostic-bundle-writer");
                thread.setDaemon(true);
                return thread;
            });
    private DiagnosticActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("diagnostics.snapshot", "diagnostics", true, "Capture client diagnostics.", arguments ->
                afterCapture("diagnostics.snapshot", context -> ActionOutcome.success("Captured client diagnostics",
                        DiagnosticsService.INSTANCE.snapshot(context.minecraft(), context.platform()))));
        builder.add("render.status", "diagnostics", true, "Read render-stack and OpenGL status.", arguments ->
                afterCapture("render.status", context -> ActionOutcome.success("Captured render-stack status",
                        DiagnosticsService.INSTANCE.renderStatus(context.platform()))));
        builder.add("diagnostics.threads", "diagnostics", true, "Capture a JVM thread dump.", arguments ->
                SimpleAction.immediate("diagnostics.threads", "Capture JVM threads", context ->
                        ActionOutcome.success("Captured JVM thread dump", Map.of("threads", DiagnosticsService.threadDump()))));
        builder.add("diagnostics.marker", "diagnostics", true, "Write a diagnostic marker to latest.log.", arguments ->
                SimpleAction.immediate("diagnostics.marker", "Write diagnostic marker", context -> {
                    String message = arguments.string("message");
                    String bounded = message.substring(0, Math.min(512, message.length()));
                    LoggerFactory.getLogger("cma/diagnostics").info("CMA DIAGNOSTIC MARKER: {}", bounded);
                    return ActionOutcome.success("Wrote diagnostic marker", Map.of("message", message));
                }), required("message", "string", "Marker text."));
        builder.add("diagnostics.bundle", "diagnostics", true, "Write a bounded diagnostic bundle.", arguments ->
                bundle(arguments.string("name")), optional("name", "string", "scenario", "Safe bundle label."));
    }

    private static SimpleAction afterCapture(String type, SimpleAction.Immediate operation) {
        return new SimpleAction(type, "Capture requested render diagnostics", context -> {
            long sequence = DiagnosticsService.INSTANCE.requestCapture();
            return new ActionRun() {
                private int ticks;
                @Override
                public ActionOutcome tick(ActionContext current) throws Exception {
                    if (DiagnosticsService.INSTANCE.captureSequence() > sequence) return operation.run(current);
                    if (++ticks >= 200) return ActionOutcome.failure("Render thread did not complete the diagnostic capture within 200 ticks");
                    return null;
                }
            };
        });
    }

    private static SimpleAction bundle(String name) {
        return new SimpleAction("diagnostics.bundle", "Write diagnostic bundle " + DiagnosticBundle.safeName(name), context -> {
            long sequence = DiagnosticsService.INSTANCE.requestCapture();
            return new ActionRun() {
                private CompletableFuture<Path> future;
                private int ticks;

                @Override
                public ActionOutcome tick(ActionContext current) {
                    if (DiagnosticsService.INSTANCE.captureSequence() <= sequence) {
                        if (++ticks >= 200) return ActionOutcome.failure("Render thread did not complete the diagnostic capture within 200 ticks");
                        return null;
                    }
                    if (future == null) {
                        var snapshot = DiagnosticsService.INSTANCE.snapshot(current.minecraft(), current.platform());
                        Path game = current.platform().gameDirectory();
                        Path runtime = EditionRuntimePaths.forGameDirectory(game).runtimeDirectory();
                        List<Map<String, Object>> mods = new ArrayList<>();
                        for (String id : List.of("cma", "iris", "oculus", "sodium", "embeddium", "distanthorizons")) {
                            current.platform().loadedModVersion(id).ifPresent(version ->
                                    mods.add(Map.of("modId", id, "displayName", id, "version", version)));
                        }
                        future = CompletableFuture.supplyAsync(() -> {
                            try { return DiagnosticBundle.write(game, runtime, name, snapshot, mods); }
                            catch (java.io.IOException exception) { throw new java.io.UncheckedIOException(exception); }
                        }, WRITER);
                        return null;
                    }
                    if (!future.isDone()) return null;
                    try {
                        return ActionOutcome.success("Wrote diagnostic bundle", Map.of("path", future.join().toString()));
                    } catch (CompletionException exception) {
                        return ActionOutcome.failure("Unable to write diagnostic bundle: " + exception.getCause());
                    }
                }

                @Override
                public void cancel(ActionContext current) {
                    if (future != null) future.cancel(true);
                }
            };
        });
    }
}
