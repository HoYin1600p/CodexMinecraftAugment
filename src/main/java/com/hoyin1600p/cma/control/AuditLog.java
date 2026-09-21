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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class AuditLog implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger(CodexMinecraftAugment.MOD_ID + "/audit");
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .registerTypeAdapter(Instant.class, (JsonSerializer<Instant>) (value, type, context) -> new JsonPrimitive(value.toString()))
            .create();

    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "cma-audit-writer");
        thread.setDaemon(true);
        return thread;
    });
    private final Path path;

    public AuditLog() {
        this(CmaRuntimePaths.currentAuditLog());
        Runtime.getRuntime().addShutdownHook(new Thread(this::close, "cma-audit-flush"));
    }

    AuditLog(Path path) { this.path = path; }

    @Override
    public void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(5, TimeUnit.SECONDS)) {
                LOGGER.warn("CMA audit shutdown flush timed out; pending records may be incomplete");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            LOGGER.warn("CMA audit shutdown flush was interrupted");
        }
    }

    public void append(ControlResult result) {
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
    }
}
