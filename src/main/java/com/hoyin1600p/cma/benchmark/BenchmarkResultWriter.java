package com.hoyin1600p.cma.benchmark;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.runtime.CmaRuntimePaths;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.zip.GZIPOutputStream;

final class BenchmarkResultWriter {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private BenchmarkResultWriter() {
    }

    static WrittenArtifacts write(BenchmarkResult result, boolean writeFrameCsv) throws IOException {
        Path directory = CmaRuntimePaths.currentInstance().resolve("benchmarks");
        Files.createDirectories(directory);
        String requested = LocalDateTime.now().format(FILE_TIME) + "-" + sanitize(result.profileName);
        String baseName = uniqueBaseName(directory, requested);
        Path json = directory.resolve(baseName + ".json");
        Path html = directory.resolve(baseName + "-report.html");
        Path summary = directory.resolve(baseName + "-summary.csv");
        Path frames = writeFrameCsv ? directory.resolve(baseName + "-frames.csv.gz") : null;
        Path telemetry = directory.resolve(baseName + "-telemetry.csv.gz");

        result.baselineComparison = findBaseline(directory, result);
        writeScreenshots(directory, baseName, result);
        result.reportArtifacts = new BenchmarkResult.ReportArtifacts();
        result.reportArtifacts.json = json.getFileName().toString();
        result.reportArtifacts.html = html.getFileName().toString();
        result.reportArtifacts.summaryCsv = summary.getFileName().toString();
        result.reportArtifacts.frameCsvGzip = frames == null ? "" : frames.getFileName().toString();
        result.reportArtifacts.telemetryCsvGzip = telemetry.getFileName().toString();
        for (BenchmarkResult.ReportScreenshot screenshot : result.screenshots) {
            if (screenshot.filename != null && !screenshot.filename.isBlank()) {
                result.reportArtifacts.screenshots.add(screenshot.filename);
            }
        }
        result.findings = BenchmarkAnalysis.findings(result);

        Files.writeString(json, GSON.toJson(result), StandardCharsets.UTF_8);
        if (frames != null) writeFrames(frames, result.trials);
        writeTelemetry(telemetry, result.trials);
        List<String> rows = summaryRows(result);
        writeSummary(summary, rows, false);
        writeSummary(directory.resolve("summary.csv"), rows, true);
        Files.writeString(html, BenchmarkHtmlReport.render(result), StandardCharsets.UTF_8);
        return new WrittenArtifacts(json, html, summary, frames, telemetry, List.copyOf(result.reportArtifacts.screenshots));
    }

    private static void writeScreenshots(Path directory, String baseName, BenchmarkResult result) throws IOException {
        for (int index = 0; index < result.screenshots.size(); index++) {
            BenchmarkResult.ReportScreenshot screenshot = result.screenshots.get(index);
            if (screenshot.jpegBytes == null || screenshot.jpegBytes.length == 0) continue;
            String filename = baseName + "-screenshot-" + String.format(Locale.ROOT, "%02d", index + 1) + ".jpg";
            Files.write(directory.resolve(filename), screenshot.jpegBytes);
            screenshot.filename = filename;
        }
    }

    static BenchmarkResult.BaselineComparison findBaseline(Path directory, BenchmarkResult current) {
        if (!validForComparison(current)) return null;
        try (var files = Files.list(directory)) {
            List<Path> candidates = files
                    .filter(path -> Files.isRegularFile(path) && path.getFileName().toString().endsWith(".json"))
                    .filter(path -> fileSize(path) <= 16_777_216L)
                    .filter(path -> safe(current.baselineFile).isEmpty() || path.getFileName().toString().equals(current.baselineFile))
                    .sorted(Comparator.comparingLong(BenchmarkResultWriter::lastModified).reversed())
                    .limit(256)
                    .toList();
            for (Path candidate : candidates) {
                try {
                    BenchmarkResult baseline = baselineFromJson(Files.readString(candidate, StandardCharsets.UTF_8));
                    if (matchingBaseline(current, baseline)) {
                        BenchmarkResult.BaselineComparison comparison = BenchmarkAnalysis.compareBaseline(current, baseline, candidate.getFileName().toString());
                        if (comparison != null && !current.independentVariables.isEmpty()) {
                            comparison.declaredChanges = BenchmarkBaselinePolicy.changes(metadataTree(baseline), metadataTree(current), current.independentVariables);
                            comparison.matchingRule += "; declared differences only: " + comparison.declaredChanges;
                        }
                        return comparison;
                    }
                } catch (Exception ignored) {
                    // A malformed or older result is not a usable baseline; continue to the next candidate.
                }
            }
        } catch (IOException ignored) {
            // Baseline discovery is optional and must never prevent the current report.
        }
        return null;
    }

    private static BenchmarkResult baselineFromJson(String json) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        BenchmarkResult result = new BenchmarkResult();
        result.profileName = string(root, "profileName");
        result.mode = string(root, "mode");
        result.startedAt = string(root, "startedAt");
        result.stopReason = string(root, "stopReason");
        result.valid = Boolean.TRUE.equals(nullableBoolean(root, "valid"));
        result.validityReason = string(root, "validityReason");
        result.routeHashSha256 = string(root, "routeHashSha256");
        result.suiteProfile = string(root, "suiteProfile");
        result.cacheClassification = string(root, "cacheClassification");
        result.factoryState = string(root, "factoryState");
        result.flightSpeedBlocksPerSecond = decimal(root, "flightSpeedBlocksPerSecond");
        result.preloadRuns = integer(root, "preloadRuns");
        result.warmupTicks = integer(root, "warmupTicks");
        result.maxTrialTicks = integer(root, "maxTrialTicks");
        result.requestedTrials = integer(root, "requestedTrials");
        if (root.has("trials") && root.get("trials").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("trials")) {
                BenchmarkResult.Trial trial = new BenchmarkResult.Trial();
                trial.completedRoute = Boolean.TRUE.equals(nullableBoolean(element.getAsJsonObject(), "completedRoute"));
                trial.frameIntervals = stats(element.getAsJsonObject().getAsJsonObject("frameIntervals"));
                result.trials.add(trial);
            }
        }
        JsonObject metadata = root.has("metadata") && root.get("metadata").isJsonObject()
                ? root.getAsJsonObject("metadata") : new JsonObject();
        result.comparisonEnvironmentSignature = environmentSignature(metadata);
        metadata.entrySet().forEach(entry -> result.metadata.put(entry.getKey(), entry.getValue()));
        JsonArray conditions = root.has("conditions") && root.get("conditions").isJsonArray()
                ? root.getAsJsonArray("conditions") : new JsonArray();
        for (JsonElement element : conditions) {
            if (!element.isJsonObject()) continue;
            JsonObject value = element.getAsJsonObject();
            BenchmarkResult.Condition condition = new BenchmarkResult.Condition();
            condition.condition = string(value, "condition");
            condition.vroOptimizationsEnabled = nullableBoolean(value, "vroOptimizationsEnabled");
            condition.trials = integer(value, "trials");
            condition.frameIntervals = stats(value.getAsJsonObject("frameIntervals"));
            condition.clientCpu = stats(value.getAsJsonObject("clientCpu"));
            JsonObject gc = value.has("gcDelta") && value.get("gcDelta").isJsonObject()
                    ? value.getAsJsonObject("gcDelta") : null;
            condition.gcDelta = gc == null ? new BenchmarkResult.GcSnapshot(0L, 0L)
                    : new BenchmarkResult.GcSnapshot(longNumber(gc, "count"), longNumber(gc, "timeMs"));
            result.conditions.add(condition);
        }
        return result;
    }

    private static BenchmarkFrameStats stats(JsonObject value) {
        if (value == null) return null;
        return new BenchmarkFrameStats(
                integer(value, "frames"), decimal(value, "minMs"), decimal(value, "medianMs"),
                decimal(value, "averageMs"), decimal(value, "maxMs"), decimal(value, "p95Ms"),
                decimal(value, "p99Ms"), decimal(value, "p999Ms"), decimal(value, "standardDeviationMs"),
                decimal(value, "averageFps"), decimal(value, "onePercentLowFps"),
                decimal(value, "pointOnePercentLowFps"), integer(value, "over16_7Ms"),
                integer(value, "over25Ms"), integer(value, "over33_3Ms"),
                integer(value, "over50Ms"), integer(value, "over100Ms")
        );
    }

    private static boolean matchingBaseline(BenchmarkResult current, BenchmarkResult baseline) {
        return validForComparison(current) && validForComparison(baseline)
                && current.conditions.size() == 1 && baseline.conditions.size() == 1
                && "Completed all measured trials".equals(current.stopReason)
                && "Completed all measured trials".equals(baseline.stopReason)
                && safe(current.profileName).equals(safe(baseline.profileName))
                && safe(current.mode).equals(safe(baseline.mode))
                && safe(current.routeHashSha256).equals(safe(baseline.routeHashSha256))
                && safe(current.suiteProfile).equals(safe(baseline.suiteProfile))
                && safe(current.cacheClassification).equals(safe(baseline.cacheClassification))
                && safe(current.factoryState).equals(safe(baseline.factoryState))
                && Double.compare(current.flightSpeedBlocksPerSecond, baseline.flightSpeedBlocksPerSecond) == 0
                && current.preloadRuns == baseline.preloadRuns
                && current.warmupTicks == baseline.warmupTicks
                && current.maxTrialTicks == baseline.maxTrialTicks
                && current.requestedTrials == baseline.requestedTrials
                && safe(current.conditions.get(0).condition).equals(safe(baseline.conditions.get(0).condition))
                && Objects.equals(current.conditions.get(0).vroOptimizationsEnabled,
                        baseline.conditions.get(0).vroOptimizationsEnabled)
                && environmentSignature(BenchmarkBaselinePolicy.withoutDeclared(metadataTree(current), current.independentVariables))
                        .equals(environmentSignature(BenchmarkBaselinePolicy.withoutDeclared(metadataTree(baseline), current.independentVariables)));
    }

    private static JsonObject metadataTree(BenchmarkResult result) {
        return GSON.toJsonTree(result.metadata).getAsJsonObject();
    }

    static boolean validForComparison(BenchmarkResult result) {
        return result.valid && result.requestedTrials > 0 && result.trials.size() == result.requestedTrials
                && result.trials.stream().allMatch(trial -> trial.completedRoute
                && trial.frameIntervals != null && trial.frameIntervals.frames() > 0);
    }

    private static String environmentSignature(BenchmarkResult result) {
        if (result.comparisonEnvironmentSignature != null) return result.comparisonEnvironmentSignature;
        JsonElement tree = GSON.toJsonTree(result.metadata);
        return tree.isJsonObject() ? environmentSignature(tree.getAsJsonObject()) : "";
    }

    private static String environmentSignature(JsonObject metadata) {
        String[] keys = {
                "minecraftVersion", "forgeVersion", "javaVersion", "javaVendor", "jvmArgs",
                "osName", "osVersion", "osArch", "availableProcessors", "maxHeapBytes",
                "renderDistance", "framerateLimit", "vsync", "fullscreen", "window", "opengl",
                "renderStack", "activeMods", "modJarFingerprints", "configFingerprints",
                "resourcePacks", "serverType", "worldSnapshotId", "world", "speedLadder",
                "renderDistanceLadder", "factoryState", "suiteProfile", "cacheClassification"
        };
        StringBuilder signature = new StringBuilder();
        for (String key : keys) {
            signature.append(key).append('=');
            JsonElement value = metadata.get(key);
            signature.append(value == null ? "<missing>" : value.toString()).append('\n');
        }
        return signature.toString();
    }

    private static Boolean nullableBoolean(JsonObject object, String key) {
        return object != null && object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsBoolean() : null;
    }

    private static String string(JsonObject object, String key) {
        return object != null && object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsString() : "";
    }

    private static int integer(JsonObject object, String key) {
        return object != null && object.has(key) ? object.get(key).getAsInt() : 0;
    }

    private static long longNumber(JsonObject object, String key) {
        return object != null && object.has(key) ? object.get(key).getAsLong() : 0L;
    }

    private static double decimal(JsonObject object, String key) {
        return object != null && object.has(key) ? object.get(key).getAsDouble() : 0.0D;
    }

    private static long fileSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException exception) {
            return Long.MAX_VALUE;
        }
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException exception) {
            return 0L;
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static void writeFrames(Path path, List<BenchmarkResult.Trial> trials) throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(path)), StandardCharsets.UTF_8
        ))) {
            writer.write("trial,condition,vroOptimizationsEnabled,frame,frameIntervalMs,clientCpuMs,gpuMs");
            writer.newLine();
            for (BenchmarkResult.Trial trial : trials) {
                int frames = trial.rawIntervalsNanos.length;
                for (int index = 0; index < frames; index++) {
                    writer.write(trial.index + "," + csv(trial.condition) + ","
                            + nullableBoolean(trial.vroOptimizationsEnabled) + "," + index + ","
                            + nanosAt(trial.rawIntervalsNanos, index) + ","
                            + nanosAt(trial.rawCpuNanos, index) + ","
                            + nanosAt(trial.rawGpuByFrameNanos, index));
                    writer.newLine();
                }
            }
        }
    }

    private static String nanosAt(long[] values, int index) {
        return index < values.length && values[index] >= 0 ? number(values[index] / 1_000_000.0D) : "";
    }

    private static void writeTelemetry(Path path, List<BenchmarkResult.Trial> trials) throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(path)), StandardCharsets.UTF_8
        ))) {
            writer.write("trial,tick,segment,phase,factoryState,speedBlocksPerSecond,x,y,z,yaw,pitch,usedHeapBytes,clientAllocatedBytes,allocationMiBPerSecond,loadedChunks,renderedChunks,entities,particles,blockEntities,createEntities,createBlockEntities,createKinetic,createBelts,createFluids,createContraptions,createTrains,meshQueue,uploadQueue,freeChunkBuffers,serverMspt,serverTps,processCpuLoad,systemCpuLoad,processCpuTimeNanos,committedVirtualMemoryBytes,gpuTotalMemoryKiB,gpuAvailableMemoryKiB");
            writer.newLine();
            for (BenchmarkResult.Trial trial : trials) {
                for (BenchmarkResult.ContextSnapshot sample : trial.periodicContext) {
                    writer.write(trial.index + "," + sample.tick + "," + csv(sample.segment) + "," + csv(sample.phase)
                            + "," + csv(sample.factoryState) + "," + number(sample.speedBlocksPerSecond)
                            + "," + number(sample.x) + "," + number(sample.y) + "," + number(sample.z)
                            + "," + number(sample.yaw) + "," + number(sample.pitch)
                            + "," + sample.usedHeapBytes + "," + sample.clientThreadAllocatedBytes
                            + "," + number(sample.clientAllocationMiBPerSecond)
                            + "," + sample.loadedChunks + "," + sample.renderedChunks + "," + sample.entityCount
                            + "," + sample.particleCount + "," + sample.blockEntityCount + "," + sample.createEntityCount
                            + "," + sample.createBlockEntityCount + "," + sample.createKineticBlockEntities
                            + "," + sample.createBelts + "," + sample.createFluidHandlers + "," + sample.createContraptions
                            + "," + sample.createTrains + "," + sample.meshQueueDepth + "," + sample.uploadQueueDepth
                            + "," + sample.freeChunkBuffers + "," + number(sample.integratedServerMspt)
                            + "," + number(sample.integratedServerTps) + "," + number(sample.processCpuLoad)
                            + "," + number(sample.systemCpuLoad) + "," + sample.processCpuTimeNanos
                            + "," + sample.committedVirtualMemoryBytes + "," + sample.gpuTotalMemoryKiB
                            + "," + sample.gpuAvailableMemoryKiB);
                    writer.newLine();
                }
            }
        }
    }

    private static List<String> summaryRows(BenchmarkResult result) {
        List<String> rows = new ArrayList<>();
        for (BenchmarkResult.Condition condition : result.conditions) {
            rows.add(row(result, "condition", -1, condition.condition, condition.vroOptimizationsEnabled,
                    true, condition.trials, condition.frameIntervals, condition.clientCpu, condition.gcDelta,
                    null, null));
        }
        for (BenchmarkResult.Trial trial : result.trials) {
            rows.add(row(result, "trial", trial.index, trial.condition, trial.vroOptimizationsEnabled,
                    trial.completedRoute, 1, trial.frameIntervals, trial.clientCpu, trial.gcDelta,
                    trial.startContext, trial.endContext));
        }
        return rows;
    }

    private static String row(
            BenchmarkResult result, String rowType, int index, String condition, Boolean vroEnabled,
            boolean completed, int trials, BenchmarkFrameStats frame, BenchmarkFrameStats cpu,
            BenchmarkResult.GcSnapshot gc, BenchmarkResult.ContextSnapshot start,
            BenchmarkResult.ContextSnapshot end
    ) {
        List<String> columns = new ArrayList<>();
        columns.add(csv(result.startedAt));
        columns.add(csv(result.finishedAt));
        columns.add(csv(result.profileName));
        columns.add(csv(result.mode));
        columns.add(csv(rowType));
        columns.add(String.valueOf(index));
        columns.add(csv(condition));
        columns.add(nullableBoolean(vroEnabled));
        columns.add(String.valueOf(completed));
        columns.add(String.valueOf(trials));
        columns.add(String.valueOf(frame == null ? 0 : frame.frames()));
        appendStats(columns, frame);
        appendStats(columns, cpu);
        columns.add(String.valueOf(gc == null ? 0L : gc.count()));
        columns.add(String.valueOf(gc == null ? 0L : gc.timeMs()));
        columns.add(String.valueOf(start == null ? 0L : start.usedHeapBytes));
        columns.add(String.valueOf(end == null ? 0L : end.usedHeapBytes));
        columns.add(String.valueOf(end == null ? 0 : end.loadedChunks));
        columns.add(String.valueOf(end == null ? 0 : end.renderedChunks));
        columns.add(String.valueOf(end == null ? 0 : end.entityCount));
        columns.add(csv(end == null ? "" : end.dimension));
        columns.add(csv(end == null ? "" : end.biome));
        columns.add(csv(result.routeHashSha256));
        columns.add(csv(result.stopReason));
        return String.join(",", columns);
    }

    private static void appendStats(List<String> columns, BenchmarkFrameStats stats) {
        columns.add(number(stats == null ? 0 : stats.averageFps()));
        columns.add(number(stats == null ? 0 : stats.onePercentLowFps()));
        columns.add(number(stats == null ? 0 : stats.pointOnePercentLowFps()));
        columns.add(number(stats == null ? 0 : stats.minMs()));
        columns.add(number(stats == null ? 0 : stats.medianMs()));
        columns.add(number(stats == null ? 0 : stats.averageMs()));
        columns.add(number(stats == null ? 0 : stats.maxMs()));
        columns.add(number(stats == null ? 0 : stats.p95Ms()));
        columns.add(number(stats == null ? 0 : stats.p99Ms()));
        columns.add(number(stats == null ? 0 : stats.p999Ms()));
        columns.add(number(stats == null ? 0 : stats.standardDeviationMs()));
        columns.add(String.valueOf(stats == null ? 0 : stats.over16_7Ms()));
        columns.add(String.valueOf(stats == null ? 0 : stats.over25Ms()));
        columns.add(String.valueOf(stats == null ? 0 : stats.over33_3Ms()));
        columns.add(String.valueOf(stats == null ? 0 : stats.over50Ms()));
        columns.add(String.valueOf(stats == null ? 0 : stats.over100Ms()));
    }

    private static void writeSummary(Path path, List<String> rows, boolean append) throws IOException {
        boolean existing = Files.isRegularFile(path) && Files.size(path) > 0;
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING)) {
            if (!append || !existing) {
                writer.write(header());
                writer.newLine();
            }
            for (String row : rows) {
                writer.write(row);
                writer.newLine();
            }
        }
    }

    private static String header() {
        return "startedAt,finishedAt,profileName,mode,rowType,index,condition,vroOptimizationsEnabled,completed,trials,frames,"
                + "frameAvgFps,frameOnePercentLowFps,framePointOnePercentLowFps,frameMinMs,frameMedianMs,frameAvgMs,frameMaxMs,frameP95Ms,frameP99Ms,frameP999Ms,frameStdDevMs,frameOver16_7Ms,frameOver25Ms,frameOver33_3Ms,frameOver50Ms,frameOver100Ms,"
                + "clientCpuAvgFps,clientCpuOnePercentLowFps,clientCpuPointOnePercentLowFps,clientCpuMinMs,clientCpuMedianMs,clientCpuAvgMs,clientCpuMaxMs,clientCpuP95Ms,clientCpuP99Ms,clientCpuP999Ms,clientCpuStdDevMs,clientCpuOver16_7Ms,clientCpuOver25Ms,clientCpuOver33_3Ms,clientCpuOver50Ms,clientCpuOver100Ms,"
                + "gcCount,gcTimeMs,startHeapBytes,endHeapBytes,loadedChunks,renderedChunks,entityCount,dimension,biome,routeHashSha256,stopReason";
    }

    private static String uniqueBaseName(Path directory, String requested) {
        String candidate = requested;
        int suffix = 2;
        while (Files.exists(directory.resolve(candidate + ".json"))) candidate = requested + "-" + suffix++;
        return candidate;
    }

    private static String sanitize(String value) {
        return value == null || value.isBlank() ? "profile" : value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String nullableBoolean(Boolean value) {
        return value == null ? "" : value.toString();
    }

    private static String csv(String value) {
        if (value == null) return "";
        String escaped = value.replace("\"", "\"\"");
        return escaped.contains(",") || escaped.contains("\"") || escaped.contains("\n")
                ? "\"" + escaped + "\"" : escaped;
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }

    record WrittenArtifacts(Path json, Path html, Path summaryCsv, Path frameCsvGzip, Path telemetryCsvGzip,
                            List<String> screenshots) {
    }
}
