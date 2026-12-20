package com.hoyin1600p.cma.control;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.runtime.CmaRuntimePaths;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class AuditLog implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger(CodexMinecraftAugment.MOD_ID + "/audit");
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .registerTypeAdapter(Instant.class, (JsonSerializer<Instant>) (value, type, context) -> new JsonPrimitive(value.toString()))
            .create();

    private static final Set<AuditLog> ACTIVE = ConcurrentHashMap.newKeySet();

    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "cma-audit-writer");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Path path;

    public AuditLog() {
        this(CmaRuntimePaths.currentAuditLog());
        ACTIVE.add(this);
        Runtime.getRuntime().addShutdownHook(new Thread(this::close, "cma-audit-flush"));
    }

    AuditLog(Path path) { this.path = path; }

    public static void closeAll() {
        closeAll(5000L);
    }

    public static void closeAll(long timeoutMs) {
        for (AuditLog auditLog : List.copyOf(ACTIVE)) {
            auditLog.close(timeoutMs);
        }
    }

    @Override
    public void close() {
        close(5000L);
    }

    public void close(long timeoutMs) {
        if (closed.compareAndSet(false, true)) {
            ACTIVE.remove(this);
            writer.shutdown();
        }
        if (writer.isTerminated()) {
            return;
        }
        try {
            if (!writer.awaitTermination(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS) && timeoutMs >= 5000L) {
                LOGGER.warn("CMA audit shutdown flush timed out; pending records may be incomplete");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            LOGGER.warn("CMA audit shutdown flush was interrupted");
        }
    }

    public void append(ControlResult result) {
        if (closed.get()) {
            return;
        }
        try {
            writer.execute(() -> {
                try {
                    Files.createDirectories(path.getParent());
                    Files.writeString(
                            path,
                            GSON.toJson(result) + System.lineSeparator(),
                            StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.WRITE,
                            StandardOpenOption.APPEND
                    );
                } catch (IOException exception) {
                    LOGGER.warn("Unable to write CMA audit record", exception);
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Audit writer was closed concurrently during shutdown.
        }
    }
}
