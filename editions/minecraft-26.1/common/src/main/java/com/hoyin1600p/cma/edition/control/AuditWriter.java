package com.hoyin1600p.cma.edition.control;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import com.hoyin1600p.cma.api.ControlResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Appends completed results to the per-instance audit.jsonl in the same record format as the Forge edition. */
public final class AuditWriter implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("cma/audit");
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .registerTypeAdapter(Instant.class,
                    (JsonSerializer<Instant>) (value, type, context) -> new JsonPrimitive(value.toString()))
            .create();

    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "cma-audit-writer");
        thread.setDaemon(true);
        return thread;
    });
    private final Path path;

    public AuditWriter(Path path) {
        this.path = path;
    }

    public void append(ControlResult result) {
        String line = GSON.toJson(result) + System.lineSeparator();
        writer.execute(() -> {
            try {
                Files.createDirectories(path.getParent());
                Files.writeString(path, line, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
            } catch (IOException exception) {
                LOGGER.warn("Unable to write CMA audit record to {}", path, exception);
            }
        });
    }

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
}
