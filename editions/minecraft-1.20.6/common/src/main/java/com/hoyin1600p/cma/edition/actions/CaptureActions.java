package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.edition.client.ClientCompat;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.mojang.blaze3d.platform.NativeImage;
import com.hoyin1600p.cma.edition.observation.CaptureCompat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;

final class CaptureActions {
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,95}");
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final int CAPTURE_DEADLINE_TICKS = 200;
    private static final ExecutorService PNG_WRITER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "cma-screenshot-writer");
        thread.setDaemon(true);
        return thread;
    });

    private CaptureActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("screenshot", "observation", true,
                "Capture the last rendered frame (world and HUD) as a private PNG under the runtime screenshots "
                        + "artifact category. Download it with the artifacts endpoint.",
                arguments -> screenshot(arguments.string("name")),
                optional("name", "string", null,
                        "Optional safe filename (letters, digits, dot, dash, underscore); .png is appended when missing."));
    }

    private static SimpleAction screenshot(String requestedName) {
        String baseName = requestedName == null
                ? "cma-" + LocalDateTime.now().format(TIMESTAMP)
                : requestedName.endsWith(".png") ? requestedName.substring(0, requestedName.length() - 4) : requestedName;
        if (!SAFE_NAME.matcher(baseName).matches()) {
            throw new IllegalArgumentException("Screenshot name must match " + SAFE_NAME.pattern());
        }
        return new SimpleAction("screenshot", "Capture screenshot " + baseName, context -> {
            Path directory = context.screenshotDirectory();
            Files.createDirectories(directory);
            Path target = uniqueTarget(directory, baseName);
            AtomicReference<ActionOutcome> completion = new AtomicReference<>();
            CaptureCompat.takeScreenshot(ClientCompat.mainRenderTarget(context.minecraft()),
                    image -> PNG_WRITER.execute(() -> completion.set(write(image, target))));
            return new ActionRun() {
                private int elapsed;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    ActionOutcome finished = completion.get();
                    if (finished != null) {
                        return finished;
                    }
                    if (++elapsed >= CAPTURE_DEADLINE_TICKS) {
                        return ActionOutcome.failure("Screenshot readback did not complete within "
                                + CAPTURE_DEADLINE_TICKS + " ticks");
                    }
                    return null;
                }
            };
        });
    }

    private static ActionOutcome write(NativeImage image, Path target) {
        try (image) {
            image.writeToFile(target);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("filename", target.getFileName().toString());
            data.put("artifactCategory", "screenshots");
            data.put("width", image.getWidth());
            data.put("height", image.getHeight());
            data.put("sha256", sha256(target));
            return ActionOutcome.success("Screenshot captured", data);
        } catch (IOException | RuntimeException exception) {
            return ActionOutcome.failure("Unable to write screenshot: " + exception);
        }
    }

    private static Path uniqueTarget(Path directory, String baseName) {
        Path candidate = directory.resolve(baseName + ".png");
        for (int suffix = 2; Files.exists(candidate); suffix++) {
            candidate = directory.resolve(baseName + "-" + suffix + ".png");
        }
        return candidate;
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(Files.readAllBytes(file)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
