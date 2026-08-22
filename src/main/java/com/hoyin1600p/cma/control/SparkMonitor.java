package com.hoyin1600p.cma.control;

import net.minecraft.network.chat.Component;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SparkMonitor {
    private static final Pattern SPARK_URL = Pattern.compile("https?://spark\\.lucko\\.me/([A-Za-z0-9_-]+)");

    private final AtomicBoolean logCaptureInstalled = new AtomicBoolean();
    private volatile Report lastReport;
    private volatile Session session;

    public void installLogCapture() {
        if (!logCaptureInstalled.compareAndSet(false, true)) {
            return;
        }
        LoggerContext context = (LoggerContext) LogManager.getContext(false);
        Configuration configuration = context.getConfiguration();
        AbstractAppender appender = new AbstractAppender(
                "CMA-Spark-URL-Capture",
                null,
                PatternLayout.createDefaultLayout(),
                true,
                Property.EMPTY_ARRAY
        ) {
            @Override
            public void append(LogEvent event) {
                if (event.getMessage() != null) {
                    handleText(event.getMessage().getFormattedMessage());
                }
            }
        };
        appender.start();
        configuration.addAppender(appender);
        configuration.getRootLogger().addAppender(appender, Level.INFO, null);
        context.updateLoggers();
    }

    public void begin() {
        begin("manual");
    }

    public void begin(String name) {
        lastReport = null;
        session = new Session(
                name == null || name.isBlank() ? "profile" : name,
                Instant.now(),
                true
        );
    }

    public void stopped() {
        Session current = session;
        if (current != null) {
            session = new Session(current.name(), current.startedAt(), false);
        }
    }

    public void handleChat(Component message) {
        if (message == null) {
            return;
        }
        handleText(message.getString());
    }

    void handleText(String text) {
        Matcher matcher = SPARK_URL.matcher(text == null ? "" : text);
        if (matcher.find()) {
            String viewerUrl = matcher.group(0);
            lastReport = new Report(
                    viewerUrl,
                    matcher.group(1),
                    viewerUrl + "?raw=1&full=true",
                    Instant.now(),
                    session == null ? "unknown" : session.name()
            );
        }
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
