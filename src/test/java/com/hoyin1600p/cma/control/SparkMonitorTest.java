package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SparkMonitorTest {
    @Test
    void capturesSparkViewerUrlFromLoggedChatText() {
        SparkMonitor monitor = new SparkMonitor();
        monitor.begin("acceptance");

        monitor.handleText("[CHAT] https://spark.lucko.me/EJRbOXF0NQ");

        assertTrue(monitor.lastReport().isPresent());
        assertEquals("https://spark.lucko.me/EJRbOXF0NQ", monitor.lastReport().orElseThrow().viewerUrl());
        assertEquals("acceptance", monitor.lastReport().orElseThrow().sessionName());
    }
}
