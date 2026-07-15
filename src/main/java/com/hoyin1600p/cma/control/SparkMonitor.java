package com.hoyin1600p.cma.control;

import net.minecraft.network.chat.Component;

import java.time.Instant;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SparkMonitor {
    private static final Pattern SPARK_URL = Pattern.compile("https?://spark\\.lucko\\.me/([A-Za-z0-9_-]+)");

    private volatile Report lastReport;

    public void begin() {
        lastReport = null;
    }

    public void handleChat(Component message) {
        if (message == null) {
            return;
        }
        Matcher matcher = SPARK_URL.matcher(message.getString());
        if (matcher.find()) {
            String viewerUrl = matcher.group(0);
            lastReport = new Report(
                    viewerUrl,
                    matcher.group(1),
                    viewerUrl + "?raw=1&full=true",
                    Instant.now()
            );
        }
    }

    public Optional<Report> lastReport() {
        return Optional.ofNullable(lastReport);
    }

    public record Report(String viewerUrl, String key, String rawDataUrl, Instant capturedAt) {
    }
}
