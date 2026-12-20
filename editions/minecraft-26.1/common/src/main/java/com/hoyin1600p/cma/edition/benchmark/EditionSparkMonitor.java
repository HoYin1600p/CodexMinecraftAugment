package com.hoyin1600p.cma.edition.benchmark;

import com.hoyin1600p.cma.edition.EditionPlatform;
import com.hoyin1600p.cma.edition.control.ChatFeed;
import net.minecraft.client.Minecraft;

import java.time.Instant;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional Spark profiler coordination for edition diagnose runs.
 * Uses {@link ChatFeed} to capture Spark report URLs without hard-depending on Spark or Log4j appenders.
 */
public final class EditionSparkMonitor {
    private static final Pattern SPARK_URL = Pattern.compile("https?://spark\\.lucko\\.me/([A-Za-z0-9_-]+)");
    private static final String START_COMMAND = "sparkc profiler start --thread *";
    private static final String STOP_COMMAND = "sparkc profiler stop";

    private volatile Report lastReport;
    private volatile Session session;
    private long chatCursor;

    public boolean isAvailable(EditionPlatform platform) {
        return platform != null && BenchmarkCompat.isModLoaded(platform, "spark");
    }

    public boolean start(Minecraft minecraft, EditionPlatform platform, ChatFeed chatFeed, String name) {
        if (!isAvailable(platform) || minecraft == null || minecraft.player == null) {
            return false;
        }
        lastReport = null;
        chatCursor = chatFeed == null ? 0L : chatFeed.latestSequence();
        session = new Session(name == null || name.isBlank() ? "profile" : name, Instant.now(), true);
        BenchmarkCompat.sendCommand(minecraft, START_COMMAND);
        return true;
    }

    public void stop(Minecraft minecraft, ChatFeed chatFeed) {
        Session current = session;
        if (current == null || !current.running()) {
            return;
        }
        if (minecraft != null && minecraft.player != null) {
            BenchmarkCompat.sendCommand(minecraft, STOP_COMMAND);
        }
        session = new Session(current.name(), current.startedAt(), false);
        pollChat(chatFeed);
    }

    public void pollChat(ChatFeed chatFeed) {
        if (chatFeed == null) {
            return;
        }
        ChatFeed.ChatBatch batch = chatFeed.after(chatCursor, 128);
        chatCursor = batch.nextSequence();
        for (ChatFeed.ChatMessage message : batch.messages()) {
            handleText(message.text());
        }
    }

    void handleText(String text) {
        Matcher matcher = SPARK_URL.matcher(text == null ? "" : text);
        if (matcher.find()) {
            String viewerUrl = matcher.group(0);
            Session current = session;
            lastReport = new Report(
                    viewerUrl,
                    matcher.group(1),
                    viewerUrl + "?raw=1&full=true",
                    Instant.now(),
                    current == null ? "unknown" : current.name()
            );
        }
    }

    public void reset() {
        session = null;
        lastReport = null;
        chatCursor = 0L;
    }

    public Optional<Report> lastReport() {
        return Optional.ofNullable(lastReport);
    }

    public Optional<Session> session() {
        return Optional.ofNullable(session);
    }

    public record Report(String viewerUrl, String key, String rawDataUrl, Instant capturedAt, String sessionName) {
    }

    public record Session(String name, Instant startedAt, boolean running) {
    }
}
