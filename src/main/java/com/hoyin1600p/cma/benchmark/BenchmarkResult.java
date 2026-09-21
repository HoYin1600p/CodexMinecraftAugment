package com.hoyin1600p.cma.benchmark;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class BenchmarkResult {
    String profileName;
    String mode;
    String startedAt;
    String finishedAt;
    String routeSource;
    String routeHashSha256;
    String stopReason;
    boolean valid;
    String baselineFile = "";
    List<String> independentVariables = List.of();
    String validityReason = "Run has not completed";
    String suiteProfile;
    String cacheClassification;
    String factoryState;
    double flightSpeedBlocksPerSecond;
    int preloadRuns;
    int warmupTicks;
    int maxTrialTicks;
    int requestedTrials;
    Map<String, Object> metadata = new LinkedHashMap<>();
    GcSnapshot gcDelta;
    List<Trial> trials = new ArrayList<>();
    List<Condition> conditions = new ArrayList<>();
    Comparison comparison;
    BaselineComparison baselineComparison;
    List<Finding> findings = new ArrayList<>();
    List<ReportScreenshot> screenshots = new ArrayList<>();
    ReportArtifacts reportArtifacts;
    Map<String, Object> sparkReport;
    Map<String, Object> telemetryCapabilities = new LinkedHashMap<>();
    transient String comparisonEnvironmentSignature;

    static final class Trial {
        int index;
        String condition;
        Boolean vroOptimizationsEnabled;
        boolean completedRoute;
        int elapsedTicks;
        double speedBlocksPerSecond;
        int renderDistance;
        String factoryState;
        BenchmarkFrameStats frameIntervals;
        BenchmarkFrameStats clientCpu;
        BenchmarkFrameStats gpuFrame;
        GcSnapshot gcDelta;
        ContextSnapshot startContext;
        ContextSnapshot endContext;
        List<ContextSnapshot> periodicContext = new ArrayList<>();
        List<Segment> segments = new ArrayList<>();
        List<Hitch> hitches = new ArrayList<>();
        Map<String, Object> instrumentation = new LinkedHashMap<>();
        transient long[] rawIntervalsNanos = new long[0];
        transient long[] rawCpuNanos = new long[0];
        transient long[] rawGpuNanos = new long[0];
        transient long[] rawGpuByFrameNanos = new long[0];
    }

    static final class Condition {
        String condition;
        Boolean vroOptimizationsEnabled;
        int trials;
        BenchmarkFrameStats frameIntervals;
        BenchmarkFrameStats clientCpu;
        BenchmarkFrameStats gpuFrame;
        GcSnapshot gcDelta;
        double trialAverageFpsMean;
        double trialAverageFpsStandardDeviation;
        double trialAverageFpsCi95;
        double trialP99MsMean;
        double trialP99MsStandardDeviation;
        double trialP99MsCi95;
        double trialClientCpuAverageMsMean;
        double trialClientCpuAverageMsStandardDeviation;
        double trialClientCpuAverageMsCi95;
    }

    static final class Comparison {
        int enabledTrials;
        int disabledTrials;
        int enabledFrames;
        int disabledFrames;
        double averageFpsDelta;
        double averageFpsDeltaPercent;
        double onePercentLowDeltaPercent;
        double pointOnePercentLowDeltaPercent;
        double frameP99ImprovementPercent;
        double frameP999ImprovementPercent;
        double clientCpuAverageImprovementPercent;
        double clientCpuP99ImprovementPercent;
        long enabledGcCount;
        long disabledGcCount;
        long enabledGcTimeMs;
        long disabledGcTimeMs;
        double gcCountImprovementPercent;
        double gcTimeImprovementPercent;
    }

    static final class BaselineComparison {
        String sourceFile;
        String baselineStartedAt;
        String matchingRule;
        Map<String, Object> declaredChanges = new LinkedHashMap<>();
        double baselineAverageFps;
        double currentAverageFps;
        double averageFpsDeltaPercent;
        double baselineOnePercentLowFps;
        double currentOnePercentLowFps;
        double onePercentLowDeltaPercent;
        double baselineP99Ms;
        double currentP99Ms;
        double p99ImprovementPercent;
        double baselineClientCpuAverageMs;
        double currentClientCpuAverageMs;
        double clientCpuImprovementPercent;
        long baselineGcTimeMs;
        long currentGcTimeMs;
        double gcTimeImprovementPercent;
    }

    static final class Finding {
        String severity;
        String title;
        String detail;

        Finding(String severity, String title, String detail) {
            this.severity = severity;
            this.title = title;
            this.detail = detail;
        }
    }

    static final class ReportScreenshot {
        String label;
        String capturedAt;
        String condition;
        int trial;
        long observationFrameId;
        int width;
        int height;
        String sha256;
        String filename;
        transient byte[] jpegBytes = new byte[0];
    }

    static final class ReportArtifacts {
        String json;
        String html;
        String summaryCsv;
        String frameCsvGzip;
        String telemetryCsvGzip;
        List<String> screenshots = new ArrayList<>();
    }

    static final class Segment {
        int order;
        String name;
        String phase;
        int frames;
        BenchmarkFrameStats frameIntervals;
        BenchmarkFrameStats clientCpu;
        BenchmarkFrameStats gpuFrame;
        int hitchesOver50Ms;
        double startX;
        double startZ;
        double endX;
        double endZ;
    }

    static final class Hitch {
        int trial;
        long frame;
        double frameMs;
        String segment;
        String phase;
        double x;
        double y;
        double z;
        float yaw;
        float pitch;
        double speedBlocksPerSecond;
        int loadedChunks;
        int meshQueueDepth;
        int uploadQueueDepth;
        String factoryState;
    }

    record GcSnapshot(long count, long timeMs) {
        GcSnapshot delta(GcSnapshot earlier) {
            return earlier == null ? this : new GcSnapshot(
                    Math.max(0L, count - earlier.count),
                    Math.max(0L, timeMs - earlier.timeMs)
            );
        }
    }

    static final class ContextSnapshot {
        long tick;
        long maxHeapBytes;
        long committedHeapBytes;
        long usedHeapBytes;
        long clientThreadAllocatedBytes;
        double clientAllocationMiBPerSecond;
        int loadedChunks;
        int renderedChunks;
        int entityCount;
        int particleCount;
        int blockEntityCount;
        int createEntityCount;
        int createBlockEntityCount;
        int createKineticBlockEntities;
        int createBelts;
        int createFluidHandlers;
        int createContraptions;
        int createTrains;
        int meshQueueDepth;
        int uploadQueueDepth;
        int freeChunkBuffers;
        double integratedServerMspt;
        double integratedServerTps;
        double processCpuLoad;
        double systemCpuLoad;
        long processCpuTimeNanos;
        long committedVirtualMemoryBytes;
        long gpuTotalMemoryKiB;
        long gpuAvailableMemoryKiB;
        String segment;
        String phase;
        String factoryState;
        double speedBlocksPerSecond;
        float yaw;
        float pitch;
        String dimension;
        String biome;
        double x;
        double y;
        double z;
    }
}
