package com.hoyin1600p.cma.benchmark;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BenchmarkHtmlReportTest {
    @Test
    void rendersSelfContainedEscapedReportWithChartsTablesFindingsAndScreenshot() {
        BenchmarkResult result = BenchmarkAnalysisTest.result(
                "factory <A>", "flight", "route-a", 110.0D, 66.0D, 18.0D, 3.6D
        );
        result.startedAt = "2026-09-01T00:00:00Z";
        result.finishedAt = "2026-09-01T00:01:00Z";
        result.stopReason = "Completed all measured trials";
        result.routeSource = "generated-flight";
        result.suiteProfile = "mixed-worst-case";
        result.cacheClassification = "warm";
        result.factoryState = "mixed";
        result.flightSpeedBlocksPerSecond = 12.0D;
        result.findings = BenchmarkAnalysis.findings(result);
        BenchmarkResult.ReportScreenshot screenshot = new BenchmarkResult.ReportScreenshot();
        screenshot.label = "factory overview";
        screenshot.capturedAt = result.startedAt;
        screenshot.width = 640;
        screenshot.height = 360;
        screenshot.observationFrameId = 7L;
        screenshot.jpegBytes = "jpeg-sample".getBytes(StandardCharsets.UTF_8);
        result.screenshots.add(screenshot);
        result.reportArtifacts = new BenchmarkResult.ReportArtifacts();
        result.reportArtifacts.json = "run.json";
        result.reportArtifacts.html = "run-report.html";
        result.reportArtifacts.summaryCsv = "run-summary.csv";
        result.reportArtifacts.frameCsvGzip = "run-frames.csv.gz";
        result.reportArtifacts.telemetryCsvGzip = "run-telemetry.csv.gz";
        result.reportArtifacts.screenshots.add("run-screenshot-01.jpg");

        String html = BenchmarkHtmlReport.render(result);

        assertTrue(html.startsWith("<!doctype html>"));
        assertTrue(html.contains("factory &lt;A&gt;"));
        assertTrue(html.contains("Condition spreadsheet"));
        assertTrue(html.contains("Frame-time timeline"));
        assertTrue(html.contains("Combined load timeline"));
        assertTrue(html.contains("Per-segment analysis"));
        assertTrue(html.contains("Spatial hitch map"));
        assertTrue(html.contains("Deep telemetry spreadsheet"));
        assertTrue(html.contains("Instrumentation and capability coverage"));
        assertTrue(html.contains("data:image/jpeg;base64,"));
        assertTrue(html.contains("run-summary.csv"));
        assertTrue(html.contains("href=\"run-summary.csv\""));
        assertTrue(html.contains("href=\"run-telemetry.csv.gz\""));
        assertTrue(html.contains("href=\"run-screenshot-01.jpg\""));
        assertFalse(html.contains("<script src="));
        assertFalse(html.contains("https://"));
    }
}
