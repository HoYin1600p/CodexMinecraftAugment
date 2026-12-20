package com.hoyin1600p.cma.benchmark;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class BenchmarkHtmlReport {
    private static final String[] COLORS = {
            "#38bdf8", "#a78bfa", "#34d399", "#fb7185", "#fbbf24", "#60a5fa"
    };

    private BenchmarkHtmlReport() {
    }

    public static String render(BenchmarkResult result) {
        StringBuilder html = new StringBuilder(64_000);
        html.append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>CMA Benchmark Report - ").append(escape(result.profileName)).append("</title>")
                .append("<style>").append(styles()).append("</style></head><body>")
                .append("<header><div><div class=\"eyebrow\">CODEX MINECRAFT AUGMENT</div><h1>")
                .append(escape(result.profileName)).append("</h1><p>Native benchmark report · ")
                .append(escape(result.mode)).append(" · ").append(escape(result.startedAt)).append("</p></div>")
                .append("<div class=\"status ").append(normalCompletion(result) ? "ok" : "warn").append("\">")
                .append(normalCompletion(result) ? "COMPLETE" : "PARTIAL").append("</div></header><main>");

        summaryCards(html, result);
        findings(html, result);
        comparisons(html, result);
        charts(html, result);
        segmentsTable(html, result);
        hitchMap(html, result);
        conditionsTable(html, result);
        trialsTable(html, result);
        telemetryTable(html, result);
        deepTelemetryTable(html, result);
        instrumentation(html, result);
        screenshots(html, result);
        environment(html, result);
        artifacts(html, result);

        html.append("</main><footer>Generated locally by CMA. Findings use deterministic thresholds and do not claim root cause without supporting telemetry.</footer>")
                .append("</body></html>");
        return html.toString();
    }

    private static void summaryCards(StringBuilder html, BenchmarkResult result) {
        BenchmarkResult.Condition primary = result.conditions.size() == 1 ? result.conditions.get(0) : null;
        BenchmarkFrameStats frame = primary == null ? null : primary.frameIntervals;
        BenchmarkFrameStats cpu = primary == null ? null : primary.clientCpu;
        html.append("<section><h2>Executive summary</h2><div class=\"cards\">");
        card(html, "Trials", result.trials.size() + " / " + result.requestedTrials, "completed / requested");
        card(html, "Average FPS", frame == null ? "—" : number(frame.averageFps()), "higher is better");
        card(html, "1% low", frame == null ? "—" : number(frame.onePercentLowFps()), "higher is better");
        card(html, "Frame p99", frame == null ? "-" : number(frame.p99Ms()) + " ms", "lower is better");
        card(html, "Render CPU", cpu == null ? "-" : number(cpu.averageMs()) + " ms", "average per frame");
        card(html, "Suite", result.suiteProfile, result.cacheClassification);
        card(html, "Factory", result.factoryState, "declared workload state");
        card(html, "Server MSPT max", number(maxContext(result, ContextMetric.MSPT)) + " ms", "integrated server samples");
        card(html, "GC time", result.gcDelta == null ? "-" : result.gcDelta.timeMs() + " ms", "whole run");
        html.append("</div><div class=\"run-meta\"><span><b>Stop reason:</b> ")
                .append(escape(result.stopReason)).append("</span><span><b>Route:</b> ")
                .append(escape(result.routeSource)).append("</span><span><b>Speed:</b> ")
                .append(number(result.flightSpeedBlocksPerSecond)).append(" blocks/s</span></div></section>");
    }

    private static void findings(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Findings and remarks</h2><div class=\"findings\">");
        if (result.findings.isEmpty()) {
            html.append("<article class=\"finding info\"><h3>No generated findings</h3><p>The raw measurements remain available below.</p></article>");
        }
        for (BenchmarkResult.Finding finding : result.findings) {
            html.append("<article class=\"finding ").append(cssToken(finding.severity)).append("\"><h3>")
                    .append(escape(finding.title)).append("</h3><p>")
                    .append(escape(finding.detail)).append("</p></article>");
        }
        html.append("</div></section>");
    }

    private static void comparisons(StringBuilder html, BenchmarkResult result) {
        if (result.comparison == null && result.baselineComparison == null) return;
        html.append("<section><h2>Improvement and regression summary</h2><div class=\"table-wrap\"><table><thead><tr>")
                .append("<th>Comparison</th><th>Average FPS</th><th>1% low</th><th>Frame p99</th><th>Render CPU</th><th>GC time</th>")
                .append("</tr></thead><tbody>");
        if (result.comparison != null) {
            BenchmarkResult.Comparison value = result.comparison;
            html.append("<tr><td>VRO enabled vs disabled</td><td>").append(signed(value.averageFpsDeltaPercent))
                    .append("</td><td>").append(signed(value.onePercentLowDeltaPercent))
                    .append("</td><td>").append(signed(value.frameP99ImprovementPercent))
                    .append(" improvement</td><td>").append(signed(value.clientCpuAverageImprovementPercent))
                    .append(" improvement</td><td>").append(signed(value.gcTimeImprovementPercent))
                    .append(" improvement</td></tr>");
        }
        if (result.baselineComparison != null) {
            BenchmarkResult.BaselineComparison value = result.baselineComparison;
            html.append("<tr><td>Prior matching run<br><small>").append(escape(value.sourceFile)).append("</small></td><td>")
                    .append(signed(value.averageFpsDeltaPercent)).append("</td><td>")
                    .append(signed(value.onePercentLowDeltaPercent)).append("</td><td>")
                    .append(signed(value.p99ImprovementPercent)).append(" improvement</td><td>")
                    .append(signed(value.clientCpuImprovementPercent)).append(" improvement</td><td>")
                    .append(signed(value.gcTimeImprovementPercent)).append(" improvement</td></tr>");
        }
        html.append("</tbody></table></div><p class=\"note\">Positive FPS/low values are better. Positive frame-time, CPU, and GC improvement values mean the current/candidate run used less time.</p></section>");
    }

    private static void charts(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Graphs</h2><div class=\"chart-grid\">");
        html.append(barChart("Average FPS by trial", trialBars(result, true), true));
        html.append(barChart("Frame p99 by trial", trialBars(result, false), false));
        html.append(frameTimeline(result));
        html.append(combinedTimeline(result));
        html.append(contextChart(result, "Heap usage", ContextMetric.HEAP));
        html.append(contextChart(result, "Integrated server MSPT", ContextMetric.MSPT));
        html.append(contextChart(result, "Chunk mesh queue", ContextMetric.MESH_QUEUE));
        html.append(contextChart(result, "Allocation rate", ContextMetric.ALLOCATION));
        html.append(contextChart(result, "Process CPU", ContextMetric.PROCESS_CPU));
        html.append(contextChart(result, "Particles", ContextMetric.PARTICLES));
        html.append("</div></section>");
    }

    private static void conditionsTable(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Condition spreadsheet</h2><div class=\"table-wrap\"><table><thead><tr>")
                .append("<th>Condition</th><th>Trials</th><th>Frames</th><th>Avg FPS</th><th>1% low</th><th>0.1% low</th>")
                .append("<th>Median ms</th><th>P95 ms</th><th>P99 ms</th><th>Max ms</th><th>&gt;50 ms</th><th>Render CPU avg</th><th>GPU avg</th><th>FPS 95% CI</th><th>P99 95% CI</th><th>GC</th>")
                .append("</tr></thead><tbody>");
        for (BenchmarkResult.Condition condition : result.conditions) {
            BenchmarkFrameStats frame = condition.frameIntervals;
            BenchmarkFrameStats cpu = condition.clientCpu;
            html.append("<tr><td>").append(escape(condition.condition)).append("</td><td>").append(condition.trials)
                    .append("</td><td>").append(frame.frames()).append("</td><td>").append(number(frame.averageFps()))
                    .append("</td><td>").append(number(frame.onePercentLowFps())).append("</td><td>")
                    .append(number(frame.pointOnePercentLowFps())).append("</td><td>").append(number(frame.medianMs()))
                    .append("</td><td>").append(number(frame.p95Ms())).append("</td><td>").append(number(frame.p99Ms()))
                    .append("</td><td>").append(number(frame.maxMs())).append("</td><td>").append(frame.over50Ms())
                    .append("</td><td>").append(number(cpu.averageMs())).append(" ms</td><td>")
                    .append(condition.gpuFrame == null || condition.gpuFrame.frames() == 0 ? "N/A" : number(condition.gpuFrame.averageMs()) + " ms").append("</td><td>±")
                    .append(number(condition.trialAverageFpsCi95)).append("</td><td>±")
                    .append(number(condition.trialP99MsCi95)).append(" ms</td><td>")
                    .append(condition.gcDelta == null ? "-" : condition.gcDelta.count() + " / " + condition.gcDelta.timeMs() + " ms")
                    .append("</td></tr>");
        }
        html.append("</tbody></table></div></section>");
    }

    private static void trialsTable(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Trial spreadsheet</h2><div class=\"table-wrap\"><table><thead><tr>")
                .append("<th>#</th><th>Condition</th><th>Route</th><th>Ticks</th><th>Frames</th><th>Avg FPS</th><th>1% low</th>")
                .append("<th>P99 ms</th><th>Max ms</th><th>&gt;50 ms</th><th>CPU avg</th><th>Heap Δ</th><th>Chunks end</th><th>Entities end</th>")
                .append("</tr></thead><tbody>");
        for (BenchmarkResult.Trial trial : result.trials) {
            long heapDelta = trial.startContext == null || trial.endContext == null ? 0L
                    : trial.endContext.usedHeapBytes - trial.startContext.usedHeapBytes;
            html.append("<tr><td>").append(trial.index).append("</td><td>").append(escape(trial.condition))
                    .append("</td><td>").append(trial.completedRoute ? "complete" : "timeout")
                    .append("</td><td>").append(trial.elapsedTicks).append("</td><td>").append(trial.frameIntervals.frames())
                    .append("</td><td>").append(number(trial.frameIntervals.averageFps())).append("</td><td>")
                    .append(number(trial.frameIntervals.onePercentLowFps())).append("</td><td>")
                    .append(number(trial.frameIntervals.p99Ms())).append("</td><td>")
                    .append(number(trial.frameIntervals.maxMs())).append("</td><td>")
                    .append(trial.frameIntervals.over50Ms()).append("</td><td>")
                    .append(number(trial.clientCpu.averageMs())).append(" ms</td><td>")
                    .append(bytes(heapDelta)).append("</td><td>")
                    .append(trial.endContext == null ? "—" : trial.endContext.loadedChunks).append("</td><td>")
                    .append(trial.endContext == null ? "—" : trial.endContext.entityCount).append("</td></tr>");
        }
        html.append("</tbody></table></div></section>");
    }

    private static void telemetryTable(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Periodic telemetry spreadsheet</h2><details><summary>Show one-second context samples</summary>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>Trial</th><th>Tick</th><th>Heap</th><th>Committed</th>")
                .append("<th>Loaded chunks</th><th>Rendered chunks</th><th>Entities</th><th>Biome</th><th>Position</th></tr></thead><tbody>");
        for (BenchmarkResult.Trial trial : result.trials) {
            for (BenchmarkResult.ContextSnapshot sample : trial.periodicContext) {
                html.append("<tr><td>").append(trial.index).append("</td><td>").append(sample.tick)
                        .append("</td><td>").append(bytes(sample.usedHeapBytes)).append("</td><td>")
                        .append(bytes(sample.committedHeapBytes)).append("</td><td>").append(sample.loadedChunks)
                        .append("</td><td>").append(sample.renderedChunks).append("</td><td>").append(sample.entityCount)
                        .append("</td><td>").append(escape(sample.biome)).append("</td><td>")
                        .append(number(sample.x)).append(", ").append(number(sample.y)).append(", ").append(number(sample.z))
                        .append("</td></tr>");
            }
        }
        html.append("</tbody></table></div></details></section>");
    }

    private static void segmentsTable(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Per-segment analysis</h2><div class=\"table-wrap\"><table><thead><tr>")
                .append("<th>Trial</th><th>Order</th><th>Segment</th><th>Phase</th><th>Frames</th><th>Avg FPS</th><th>P99</th><th>CPU avg</th><th>GPU avg</th><th>Hitches</th><th>Path X/Z</th>")
                .append("</tr></thead><tbody>");
        for (BenchmarkResult.Trial trial : result.trials) {
            for (BenchmarkResult.Segment segment : trial.segments) {
                html.append("<tr><td>").append(trial.index).append("</td><td>").append(segment.order)
                        .append("</td><td>").append(escape(segment.name)).append("</td><td>").append(escape(segment.phase))
                        .append("</td><td>").append(segment.frames).append("</td><td>").append(number(segment.frameIntervals.averageFps()))
                        .append("</td><td>").append(number(segment.frameIntervals.p99Ms())).append(" ms</td><td>")
                        .append(number(segment.clientCpu.averageMs())).append(" ms</td><td>")
                        .append(segment.gpuFrame == null || segment.gpuFrame.frames() == 0 ? "N/A" : number(segment.gpuFrame.averageMs()) + " ms")
                        .append("</td><td>").append(segment.hitchesOver50Ms).append("</td><td>")
                        .append(number(segment.startX)).append(",").append(number(segment.startZ)).append(" to ")
                        .append(number(segment.endX)).append(",").append(number(segment.endZ)).append("</td></tr>");
            }
        }
        html.append("</tbody></table></div></section>");
    }

    private static void hitchMap(StringBuilder html, BenchmarkResult result) {
        List<BenchmarkResult.Hitch> hitches = new ArrayList<>();
        for (BenchmarkResult.Trial trial : result.trials) hitches.addAll(trial.hitches);
        html.append("<section><h2>Spatial hitch map</h2><p class=\"note\">Marker size and color scale with frame time; each short line shows camera yaw.</p><div class=\"chart\"><svg viewBox=\"0 0 1000 560\">");
        if (hitches.isEmpty()) {
            html.append("<text x=\"500\" y=\"285\" class=\"svg-muted\" text-anchor=\"middle\">No detailed hitches crossed the configured threshold</text>");
        } else {
            double minX = hitches.stream().mapToDouble(h -> h.x).min().orElse(0);
            double maxX = hitches.stream().mapToDouble(h -> h.x).max().orElse(1);
            double minZ = hitches.stream().mapToDouble(h -> h.z).min().orElse(0);
            double maxZ = hitches.stream().mapToDouble(h -> h.z).max().orElse(1);
            if (maxX <= minX) maxX = minX + 1;
            if (maxZ <= minZ) maxZ = minZ + 1;
            for (BenchmarkResult.Hitch hitch : hitches) {
                double x = 50 + (hitch.x - minX) * 900 / (maxX - minX);
                double y = 510 - (hitch.z - minZ) * 460 / (maxZ - minZ);
                double radius = Math.min(16, 3 + hitch.frameMs / 25);
                double angle = Math.toRadians(hitch.yaw);
                double line = radius + 8;
                String color = hitch.frameMs >= 100 ? "#fb7185" : hitch.frameMs >= 50 ? "#fbbf24" : "#38bdf8";
                html.append("<circle cx=\"").append(number(x)).append("\" cy=\"").append(number(y))
                        .append("\" r=\"").append(number(radius)).append("\" fill=\"").append(color)
                        .append("\" opacity=\".72\"><title>")
                        .append(escape("T" + hitch.trial + " " + hitch.segment + " " + number(hitch.frameMs)
                                + "ms at " + number(hitch.x) + "," + number(hitch.z))).append("</title></circle>")
                        .append("<line x1=\"").append(number(x)).append("\" y1=\"").append(number(y))
                        .append("\" x2=\"").append(number(x - Math.sin(angle) * line)).append("\" y2=\"")
                        .append(number(y + Math.cos(angle) * line)).append("\" stroke=\"").append(color).append("\"/>");
            }
        }
        html.append("</svg></div></section>");
    }

    private static void deepTelemetryTable(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Deep telemetry spreadsheet</h2><details><summary>Show server, queues, allocation, Create, process, and GPU-memory samples</summary>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>Trial</th><th>Tick</th><th>Segment / phase</th><th>Alloc MiB/s</th><th>Mesh/upload/free</th><th>Entities/particles</th><th>Create kinetic/belts/fluids</th><th>Contraptions/trains</th><th>MSPT/TPS</th><th>CPU proc/sys</th><th>VRAM avail</th><th>Speed/yaw</th></tr></thead><tbody>");
        for (BenchmarkResult.Trial trial : result.trials) {
            for (BenchmarkResult.ContextSnapshot sample : trial.periodicContext) {
                html.append("<tr><td>").append(trial.index).append("</td><td>").append(sample.tick)
                        .append("</td><td>").append(escape(sample.segment)).append(" / ").append(escape(sample.phase))
                        .append("</td><td>").append(number(sample.clientAllocationMiBPerSecond))
                        .append("</td><td>").append(sample.meshQueueDepth).append(" / ").append(sample.uploadQueueDepth).append(" / ").append(sample.freeChunkBuffers)
                        .append("</td><td>").append(sample.entityCount).append(" / ").append(sample.particleCount)
                        .append("</td><td>").append(sample.createKineticBlockEntities).append(" / ").append(sample.createBelts).append(" / ").append(sample.createFluidHandlers)
                        .append("</td><td>").append(sample.createContraptions).append(" / ").append(sample.createTrains)
                        .append("</td><td>").append(number(sample.integratedServerMspt)).append(" / ").append(number(sample.integratedServerTps))
                        .append("</td><td>").append(number(sample.processCpuLoad * 100)).append("% / ").append(number(sample.systemCpuLoad * 100)).append("%")
                        .append("</td><td>").append(sample.gpuAvailableMemoryKiB <= 0 ? "-" : bytes(sample.gpuAvailableMemoryKiB * 1024L))
                        .append("</td><td>").append(number(sample.speedBlocksPerSecond)).append(" / ").append(number(sample.yaw)).append(" deg</td></tr>");
            }
        }
        html.append("</tbody></table></div></details></section>");
    }

    private static void instrumentation(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Instrumentation and capability coverage</h2><div class=\"table-wrap\"><table><thead><tr><th>Scope</th><th>Metric</th><th>Value</th></tr></thead><tbody>");
        for (Map.Entry<String, Object> entry : result.telemetryCapabilities.entrySet()) {
            html.append(metricRow("capability", entry));
        }
        for (BenchmarkResult.Trial trial : result.trials) {
            for (Map.Entry<String, Object> entry : trial.instrumentation.entrySet()) {
                html.append(metricRow("trial " + trial.index, entry));
            }
        }
        html.append("</tbody></table></div><p class=\"note\">Unavailable counters are labeled rather than inferred. Spark remains a separate diagnostic replay and is not included in scored frame results.</p></section>");
    }

    private static String metricRow(String scope, Map.Entry<String, Object> entry) {
        return "<tr><td>" + escape(scope) + "</td><td>" + escape(entry.getKey()) + "</td><td>"
                + escape(compact(entry.getValue())) + "</td></tr>";
    }

    private static void screenshots(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Benchmark screenshots</h2>");
        if (result.screenshots.isEmpty()) {
            html.append("<p class=\"empty\">No screenshot completed during an unmeasured benchmark phase.</p></section>");
            return;
        }
        html.append("<div class=\"shots\">");
        for (BenchmarkResult.ReportScreenshot screenshot : result.screenshots) {
            html.append("<figure>");
            if (screenshot.jpegBytes.length > 0) {
                html.append("<img loading=\"lazy\" alt=\"").append(escapeAttribute(screenshot.label))
                        .append("\" src=\"data:image/jpeg;base64,")
                        .append(Base64.getEncoder().encodeToString(screenshot.jpegBytes)).append("\">");
            }
            html.append("<figcaption><b>").append(escape(screenshot.label)).append("</b><br><small>")
                    .append(escape(screenshot.capturedAt)).append(" · ").append(screenshot.width).append("×")
                    .append(screenshot.height).append(" · observation ").append(screenshot.observationFrameId)
                    .append("</small></figcaption></figure>");
        }
        html.append("</div></section>");
    }

    private static void environment(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Environment and reproducibility</h2><div class=\"table-wrap\"><table><tbody>")
                .append(row("Route SHA-256", result.routeHashSha256))
                .append(row("Started", result.startedAt)).append(row("Finished", result.finishedAt))
                .append(row("Warmup ticks", String.valueOf(result.warmupTicks)))
                .append(row("Preload runs", String.valueOf(result.preloadRuns)))
                .append(row("Trial timeout", result.maxTrialTicks + " ticks"));
        for (Map.Entry<String, Object> entry : result.metadata.entrySet()) {
            html.append(row(entry.getKey(), compact(entry.getValue())));
        }
        html.append("</tbody></table></div></section>");
    }

    private static void artifacts(StringBuilder html, BenchmarkResult result) {
        html.append("<section><h2>Report files</h2><p>The HTML is self-contained. CSV files can be opened as spreadsheets, and the gzip file contains raw frame samples.</p>")
                .append("<div class=\"table-wrap\"><table><tbody>");
        if (result.reportArtifacts != null) {
            html.append(fileRow("JSON", result.reportArtifacts.json))
                    .append(fileRow("HTML", result.reportArtifacts.html))
                    .append(fileRow("Summary CSV", result.reportArtifacts.summaryCsv))
                    .append(fileRow("Raw frame CSV (gzip)", result.reportArtifacts.frameCsvGzip))
                    .append(fileRow("Telemetry CSV (gzip)", result.reportArtifacts.telemetryCsvGzip));
            for (String screenshot : result.reportArtifacts.screenshots) {
                html.append(fileRow("Screenshot JPEG", screenshot));
            }
        }
        html.append("</tbody></table></div></section>");
    }

    private static String fileRow(String label, String filename) {
        if (filename == null || filename.isBlank()) return row(label, "not generated");
        return "<tr><th>" + escape(label) + "</th><td><a href=\"" + escapeAttribute(filename)
                + "\">" + escape(filename) + "</a></td></tr>";
    }

    private static List<Bar> trialBars(BenchmarkResult result, boolean fps) {
        List<Bar> bars = new ArrayList<>();
        for (int index = 0; index < result.trials.size(); index++) {
            BenchmarkResult.Trial trial = result.trials.get(index);
            bars.add(new Bar("T" + trial.index, fps ? trial.frameIntervals.averageFps() : trial.frameIntervals.p99Ms(),
                    COLORS[index % COLORS.length]));
        }
        return bars;
    }

    private static String barChart(String title, List<Bar> bars, boolean higherBetter) {
        StringBuilder out = new StringBuilder("<article class=\"chart\"><h3>").append(escape(title))
                .append("</h3><div class=\"chart-sub\">").append(higherBetter ? "Higher is better" : "Lower is better")
                .append("</div><svg viewBox=\"0 0 720 280\" role=\"img\" aria-label=\"")
                .append(escapeAttribute(title)).append("\">");
        if (bars.isEmpty()) return out.append("<text x=\"360\" y=\"145\" class=\"svg-muted\" text-anchor=\"middle\">No trial data</text></svg></article>").toString();
        double max = bars.stream().mapToDouble(Bar::value).max().orElse(1.0D);
        max = Math.max(1.0D, max * 1.12D);
        double slot = 640.0D / bars.size();
        for (int index = 0; index < bars.size(); index++) {
            Bar bar = bars.get(index);
            double height = 205.0D * bar.value / max;
            double x = 55.0D + index * slot + slot * 0.15D;
            double width = slot * 0.70D;
            double y = 225.0D - height;
            out.append("<rect x=\"").append(number(x)).append("\" y=\"").append(number(y))
                    .append("\" width=\"").append(number(width)).append("\" height=\"").append(number(height))
                    .append("\" rx=\"5\" fill=\"").append(bar.color).append("\"/>")
                    .append("<text x=\"").append(number(x + width / 2)).append("\" y=\"").append(number(Math.max(14, y - 7)))
                    .append("\" text-anchor=\"middle\">").append(number(bar.value)).append("</text>")
                    .append("<text x=\"").append(number(x + width / 2)).append("\" y=\"248\" text-anchor=\"middle\" class=\"svg-muted\">")
                    .append(escape(bar.label)).append("</text>");
        }
        return out.append("<line x1=\"48\" y1=\"225\" x2=\"704\" y2=\"225\" class=\"axis\"/></svg></article>").toString();
    }

    private static String frameTimeline(BenchmarkResult result) {
        List<Long> values = new ArrayList<>();
        for (BenchmarkResult.Trial trial : result.trials) for (long value : trial.rawIntervalsNanos) values.add(value);
        StringBuilder out = new StringBuilder("<article class=\"chart wide\"><h3>Frame-time timeline</h3><div class=\"chart-sub\">Downsampled raw intervals; lower is better</div><svg viewBox=\"0 0 1440 300\">");
        if (values.isEmpty()) return out.append("<text x=\"720\" y=\"155\" class=\"svg-muted\" text-anchor=\"middle\">No raw frame data</text></svg></article>").toString();
        int points = Math.min(1200, values.size());
        double maxMs = values.stream().mapToDouble(value -> value / 1_000_000.0D).max().orElse(50.0D);
        maxMs = Math.max(50.0D, Math.min(maxMs, 250.0D));
        StringBuilder polyline = new StringBuilder();
        for (int point = 0; point < points; point++) {
            int start = point * values.size() / points;
            int end = Math.max(start + 1, (point + 1) * values.size() / points);
            double bucketMax = 0.0D;
            for (int index = start; index < end; index++) bucketMax = Math.max(bucketMax, values.get(index) / 1_000_000.0D);
            double x = 55.0D + point * 1340.0D / Math.max(1, points - 1);
            double y = 255.0D - Math.min(maxMs, bucketMax) * 215.0D / maxMs;
            if (!polyline.isEmpty()) polyline.append(' ');
            polyline.append(number(x)).append(',').append(number(y));
        }
        for (double threshold : new double[]{16.7D, 33.3D, 50.0D, 100.0D}) {
            if (threshold > maxMs) continue;
            double y = 255.0D - threshold * 215.0D / maxMs;
            out.append("<line x1=\"55\" y1=\"").append(number(y)).append("\" x2=\"1395\" y2=\"")
                    .append(number(y)).append("\" class=\"grid\"/><text x=\"8\" y=\"").append(number(y + 4))
                    .append("\" class=\"svg-muted\">").append(number(threshold)).append("ms</text>");
        }
        return out.append("<polyline points=\"").append(polyline).append("\" fill=\"none\" stroke=\"#38bdf8\" stroke-width=\"2\"/>")
                .append("<line x1=\"55\" y1=\"255\" x2=\"1395\" y2=\"255\" class=\"axis\"/></svg></article>").toString();
    }

    private static String contextChart(BenchmarkResult result, String title, ContextMetric metric) {
        List<Double> values = new ArrayList<>();
        for (BenchmarkResult.Trial trial : result.trials) {
            for (BenchmarkResult.ContextSnapshot sample : trial.periodicContext) values.add(metric.value(sample));
        }
        StringBuilder out = new StringBuilder("<article class=\"chart\"><h3>").append(escape(title))
                .append("</h3><div class=\"chart-sub\">One sample per second of measured flight</div><svg viewBox=\"0 0 720 280\">");
        if (values.isEmpty()) return out.append("<text x=\"360\" y=\"145\" class=\"svg-muted\" text-anchor=\"middle\">No periodic samples</text></svg></article>").toString();
        double min = values.stream().mapToDouble(Double::doubleValue).min().orElse(0.0D);
        double max = values.stream().mapToDouble(Double::doubleValue).max().orElse(1.0D);
        if (max <= min) max = min + 1.0D;
        StringBuilder points = new StringBuilder();
        for (int index = 0; index < values.size(); index++) {
            double x = 55.0D + index * 640.0D / Math.max(1, values.size() - 1);
            double y = 225.0D - (values.get(index) - min) * 185.0D / (max - min);
            if (!points.isEmpty()) points.append(' ');
            points.append(number(x)).append(',').append(number(y));
        }
        return out.append("<text x=\"10\" y=\"44\" class=\"svg-muted\">").append(escape(metric.format(max)))
                .append("</text><text x=\"10\" y=\"225\" class=\"svg-muted\">").append(escape(metric.format(min)))
                .append("</text><polyline points=\"").append(points).append("\" fill=\"none\" stroke=\"#a78bfa\" stroke-width=\"3\"/>")
                .append("<line x1=\"55\" y1=\"225\" x2=\"695\" y2=\"225\" class=\"axis\"/></svg></article>").toString();
    }

    private static String combinedTimeline(BenchmarkResult result) {
        List<BenchmarkResult.ContextSnapshot> samples = new ArrayList<>();
        for (BenchmarkResult.Trial trial : result.trials) samples.addAll(trial.periodicContext);
        StringBuilder out = new StringBuilder("<article class=\"chart wide\"><h3>Combined load timeline</h3><div class=\"chart-sub\">Each series is independently normalized to expose timing relationships; tables retain exact values</div><svg viewBox=\"0 0 1440 310\">");
        if (samples.isEmpty()) return out.append("<text x=\"720\" y=\"155\" class=\"svg-muted\" text-anchor=\"middle\">No periodic samples</text></svg></article>").toString();
        ContextMetric[] metrics = {ContextMetric.MSPT, ContextMetric.MESH_QUEUE, ContextMetric.ALLOCATION, ContextMetric.PROCESS_CPU};
        String[] labels = {"MSPT", "mesh queue", "allocation", "process CPU"};
        for (int metricIndex = 0; metricIndex < metrics.length; metricIndex++) {
            ContextMetric metric = metrics[metricIndex];
            double max = samples.stream().mapToDouble(metric::value).max().orElse(1);
            double min = samples.stream().mapToDouble(metric::value).min().orElse(0);
            if (max <= min) max = min + 1;
            StringBuilder points = new StringBuilder();
            for (int index = 0; index < samples.size(); index++) {
                double x = 55 + index * 1340.0 / Math.max(1, samples.size() - 1);
                double y = 255 - (metric.value(samples.get(index)) - min) * 205 / (max - min);
                if (!points.isEmpty()) points.append(' ');
                points.append(number(x)).append(',').append(number(y));
            }
            out.append("<polyline points=\"").append(points).append("\" fill=\"none\" stroke=\"")
                    .append(COLORS[metricIndex]).append("\" stroke-width=\"2\"/>")
                    .append("<text x=\"").append(65 + metricIndex * 190).append("\" y=\"288\" fill=\"")
                    .append(COLORS[metricIndex]).append("\">").append(labels[metricIndex]).append("</text>");
        }
        return out.append("<line x1=\"55\" y1=\"255\" x2=\"1395\" y2=\"255\" class=\"axis\"/></svg></article>").toString();
    }

    private static double maxContext(BenchmarkResult result, ContextMetric metric) {
        double max = 0;
        for (BenchmarkResult.Trial trial : result.trials) {
            for (BenchmarkResult.ContextSnapshot sample : trial.periodicContext) max = Math.max(max, metric.value(sample));
        }
        return max;
    }

    private static void card(StringBuilder html, String label, String value, String note) {
        html.append("<article class=\"card\"><span>").append(escape(label)).append("</span><strong>")
                .append(escape(value)).append("</strong><small>").append(escape(note)).append("</small></article>");
    }

    private static String row(String label, String value) {
        return "<tr><th>" + escape(label) + "</th><td>" + escape(value) + "</td></tr>";
    }

    private static String compact(Object value) {
        if (value == null) return "";
        if (value instanceof Map<?, ?> map) {
            StringBuilder out = new StringBuilder();
            map.forEach((key, nested) -> {
                if (!out.isEmpty()) out.append(" · ");
                out.append(key).append('=').append(compact(nested));
            });
            return out.toString();
        }
        if (value instanceof Iterable<?> iterable) {
            StringBuilder out = new StringBuilder();
            for (Object nested : iterable) {
                if (!out.isEmpty()) out.append(", ");
                out.append(compact(nested));
            }
            return out.toString();
        }
        return String.valueOf(value);
    }

    private static boolean normalCompletion(BenchmarkResult result) {
        return "Completed all measured trials".equals(result.stopReason);
    }

    private static String bytes(long value) {
        double absolute = Math.abs((double) value);
        String sign = value < 0 ? "-" : "";
        if (absolute >= 1_073_741_824D) return sign + number(absolute / 1_073_741_824D) + " GiB";
        if (absolute >= 1_048_576D) return sign + number(absolute / 1_048_576D) + " MiB";
        if (absolute >= 1024D) return sign + number(absolute / 1024D) + " KiB";
        return value + " B";
    }

    private static String signed(double value) {
        return String.format(Locale.ROOT, "%+.2f%%", value);
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String cssToken(String value) {
        return value == null ? "info" : value.replaceAll("[^a-z-]", "");
    }

    private static String escape(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String escapeAttribute(String value) {
        return escape(value).replace("\r", " ").replace("\n", " ");
    }

    private static String styles() {
        return """
                :root{color-scheme:dark;--bg:#07111f;--panel:#0d1b2d;--line:#20334b;--text:#e6edf7;--muted:#91a4bc;--blue:#38bdf8;--green:#34d399;--red:#fb7185;--amber:#fbbf24}*{box-sizing:border-box}body{margin:0;background:linear-gradient(145deg,#07111f,#0a1626 42%,#091522);color:var(--text);font:14px/1.5 Inter,Segoe UI,Arial,sans-serif}header{display:flex;justify-content:space-between;gap:24px;align-items:flex-start;padding:42px max(24px,calc((100% - 1480px)/2));border-bottom:1px solid var(--line);background:#091522cc}h1{font-size:38px;line-height:1.1;margin:5px 0 8px}h2{font-size:22px;margin:0 0 16px}h3{margin:0 0 7px}.eyebrow{color:var(--blue);font-weight:800;letter-spacing:.14em;font-size:11px}header p,.note,.chart-sub,.empty{color:var(--muted);margin:0}.status{padding:9px 14px;border-radius:999px;font-weight:800;letter-spacing:.08em}.status.ok{background:#123a30;color:#74e7bd}.status.warn{background:#46232d;color:#ff9aad}main{max-width:1480px;margin:auto;padding:28px 24px 60px}section{margin:0 0 30px;background:#0b1828d9;border:1px solid var(--line);border-radius:16px;padding:22px;box-shadow:0 12px 34px #0003}.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:12px}.card{background:var(--panel);border:1px solid var(--line);border-radius:12px;padding:15px}.card span,.card small{display:block;color:var(--muted)}.card strong{display:block;font-size:25px;margin:5px 0}.run-meta{display:flex;gap:18px;flex-wrap:wrap;margin-top:16px;color:var(--muted)}.findings{display:grid;grid-template-columns:repeat(auto-fit,minmax(300px,1fr));gap:12px}.finding{border-left:4px solid var(--blue);background:var(--panel);padding:14px 16px;border-radius:8px}.finding p{margin:0;color:#c4d1e1}.finding.improvement{border-color:var(--green)}.finding.regression{border-color:var(--red)}.finding.warning{border-color:var(--amber)}.chart-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:14px}.chart{background:var(--panel);border:1px solid var(--line);border-radius:12px;padding:15px}.chart.wide{grid-column:1/-1}.chart svg{width:100%;height:auto;margin-top:8px}svg text{fill:var(--text);font:12px Segoe UI,Arial}.svg-muted{fill:var(--muted)}.axis{stroke:#57708f;stroke-width:1}.grid{stroke:#263b53;stroke-width:1;stroke-dasharray:5 5}.table-wrap{overflow:auto;border:1px solid var(--line);border-radius:10px}table{width:100%;border-collapse:collapse;background:#0b1726}th,td{padding:10px 12px;border-bottom:1px solid var(--line);text-align:right;white-space:nowrap}th{color:#b7c7d9;background:#102137;font-weight:700}th:first-child,td:first-child{text-align:left}tbody tr:hover{background:#102137}.shots{display:grid;grid-template-columns:repeat(auto-fit,minmax(300px,1fr));gap:15px}.shots figure{margin:0;background:var(--panel);border:1px solid var(--line);border-radius:12px;overflow:hidden}.shots img{display:block;width:100%;height:auto;background:#02060b}.shots figcaption{padding:12px}.shots small{color:var(--muted)}details summary{cursor:pointer;color:var(--blue);font-weight:700;margin-bottom:12px}footer{padding:24px;text-align:center;color:var(--muted);border-top:1px solid var(--line)}@media(max-width:800px){header{padding:26px 20px}h1{font-size:30px}.chart-grid{grid-template-columns:1fr}.chart.wide{grid-column:auto}main{padding:18px 12px}section{padding:16px}}@media print{body{background:#fff;color:#111}header,section,.card,.chart,.finding{background:#fff;color:#111;box-shadow:none}header p,.note,.chart-sub,.empty,.run-meta,.card span,.card small,.finding p{color:#444}section{break-inside:avoid}.table-wrap{overflow:visible}svg text{fill:#111}.svg-muted{fill:#555}}
                """;
    }

    private record Bar(String label, double value, String color) {
    }

    private enum ContextMetric {
        HEAP {
            double value(BenchmarkResult.ContextSnapshot sample) { return sample.usedHeapBytes / 1_048_576.0D; }
            String format(double value) { return number(value) + " MiB"; }
        },
        CHUNKS {
            double value(BenchmarkResult.ContextSnapshot sample) { return sample.loadedChunks; }
            String format(double value) { return number(value); }
        },
        RENDERED_CHUNKS {
            double value(BenchmarkResult.ContextSnapshot sample) { return sample.renderedChunks; }
            String format(double value) { return number(value); }
        },
        MSPT {
            double value(BenchmarkResult.ContextSnapshot sample) { return sample.integratedServerMspt; }
            String format(double value) { return number(value) + " ms"; }
        },
        MESH_QUEUE {
            double value(BenchmarkResult.ContextSnapshot sample) { return sample.meshQueueDepth; }
            String format(double value) { return number(value); }
        },
        ALLOCATION {
            double value(BenchmarkResult.ContextSnapshot sample) { return sample.clientAllocationMiBPerSecond; }
            String format(double value) { return number(value) + " MiB/s"; }
        },
        PROCESS_CPU {
            double value(BenchmarkResult.ContextSnapshot sample) { return sample.processCpuLoad * 100.0D; }
            String format(double value) { return number(value) + "%"; }
        },
        PARTICLES {
            double value(BenchmarkResult.ContextSnapshot sample) { return sample.particleCount; }
            String format(double value) { return number(value); }
        };

        abstract double value(BenchmarkResult.ContextSnapshot sample);
        abstract String format(double value);
    }
}
