package com.hoyin1600p.cma.diagnostic;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

public final class DiagnosticLogBuffer extends AbstractAppender {
    private static final int MAX_EVENTS = 1000;

    private final Deque<Entry> events = new ArrayDeque<>();

    public DiagnosticLogBuffer() {
        super("CMA-Diagnostic-Log-Buffer", null, PatternLayout.createDefaultLayout(), true, Property.EMPTY_ARRAY);
    }

    public void install() {
        LoggerContext context = (LoggerContext) LogManager.getContext(false);
        Configuration configuration = context.getConfiguration();
        start();
        configuration.addAppender(this);
        configuration.getRootLogger().addAppender(this, Level.WARN, null);
        context.updateLoggers();
    }

    @Override
    public void append(LogEvent event) {
        String logger = event.getLoggerName() == null ? "" : event.getLoggerName();
        String message = event.getMessage() == null ? "" : event.getMessage().getFormattedMessage();
        String searchable = (logger + " " + message).toLowerCase(Locale.ROOT);
        boolean relevant = event.getLevel().isMoreSpecificThan(Level.WARN)
                || searchable.contains("shader")
                || searchable.contains("oculus")
                || searchable.contains("iris")
                || searchable.contains("distanthorizons")
                || searchable.contains("distant horizons")
                || searchable.contains("framebuffer")
                || searchable.contains("opengl");
        if (!relevant || logger.equals("cma/diagnostics")) {
            return;
        }
        String thrown = event.getThrown() == null ? "" : event.getThrown().toString();
        Entry entry = new Entry(
                Instant.ofEpochMilli(event.getTimeMillis()).toString(),
                event.getLevel().name(),
                logger,
                bounded(message, 4000),
                bounded(thrown, 4000),
                event.getThreadName()
        );
        synchronized (this) {
            events.addLast(entry);
            while (events.size() > MAX_EVENTS) {
                events.removeFirst();
            }
        }
    }

    public synchronized List<Entry> recent(int limit) {
        int bounded = Math.max(0, Math.min(limit, events.size()));
        List<Entry> result = new ArrayList<>(bounded);
        int skip = events.size() - bounded;
        int index = 0;
        for (Entry entry : events) {
            if (index++ >= skip) {
                result.add(entry);
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static String bounded(String value, int length) {
        return value.length() <= length ? value : value.substring(0, length);
    }

    public record Entry(String capturedAt, String level, String logger, String message, String thrown, String thread) {
    }
}
