package com.hoyin1600p.cma.control;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ControlResult;
import net.minecraftforge.fml.loading.FMLPaths;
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

public final class AuditLog {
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
    private final Path path = FMLPaths.CONFIGDIR.get().resolve("cma").resolve("audit.jsonl");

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
