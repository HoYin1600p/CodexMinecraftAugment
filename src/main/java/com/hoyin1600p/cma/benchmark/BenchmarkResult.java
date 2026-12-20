package com.hoyin1600p.cma.benchmark;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class BenchmarkResult {
    public String profileName;
    public String mode;
    public String startedAt;
    public String finishedAt;
    public String routeSource;
    public String routeHashSha256;
    public String stopReason;
    public boolean valid;
    public String baselineFile = "";
    public List<String> independentVariables = List.of();
    public String validityReason = "Run has not completed";
    public String suiteProfile;
    public String cacheClassification;
    public String factoryState;
    public double flightSpeedBlocksPerSecond;
    public int preloadRuns;
    public int warmupTicks;
    public int maxTrialTicks;
    public int requestedTrials;
    public Map<String, Object> metadata = new LinkedHashMap<>();
    public GcSnapshot gcDelta;
    public List<Trial> trials = new ArrayList<>();
    public List<Condition> conditions = new ArrayList<>();
    public Comparison comparison;
    public BaselineComparison baselineComparison;
    public List<Finding> findings = new ArrayList<>();
    public List<ReportScreenshot> screenshots = new ArrayList<>();
    public ReportArtifacts reportArtifacts;
    public Map<String, Object> sparkReport;
    public Map<String, Object> telemetryCapabilities = new LinkedHashMap<>();
    public transient String comparisonEnvironmentSignature;

    public BenchmarkResult() {
    }

    public static final class Trial {
        public int index;
        public String condition;
        public Boolean vroOptimizationsEnabled;
        public boolean completedRoute;
        public int elapsedTicks;
        public double speedBlocksPerSecond;
        public int renderDistance;
        public String factoryState;
        public BenchmarkFrameStats frameIntervals;
        public BenchmarkFrameStats clientCpu;
        public BenchmarkFrameStats gpuFrame;
        public GcSnapshot gcDelta;
        public ContextSnapshot startContext;
        public ContextSnapshot endContext;
        public List<ContextSnapshot> periodicContext = new ArrayList<>();
        public List<Segment> segments = new ArrayList<>();
        public List<Hitch> hitches = new ArrayList<>();
        public Map<String, Object> instrumentation = new LinkedHashMap<>();
        public transient long[] rawIntervalsNanos = new long[0];
        public transient long[] rawCpuNanos = new long[0];
        public transient long[] rawGpuNanos = new long[0];
        public transient long[] rawGpuByFrameNanos = new long[0];

        public Trial() {
        }
    }

    public static final class Condition {
        public String condition;
        public Boolean vroOptimizationsEnabled;
        public int trials;
        public BenchmarkFrameStats frameIntervals;
        public BenchmarkFrameStats clientCpu;
        public BenchmarkFrameStats gpuFrame;
        public GcSnapshot gcDelta;
        public double trialAverageFpsMean;
        public double trialAverageFpsStandardDeviation;
        public double trialAverageFpsCi95;
        public double trialP99MsMean;
        public double trialP99MsStandardDeviation;
        public double trialP99MsCi95;
        public double trialClientCpuAverageMsMean;
        public double trialClientCpuAverageMsStandardDeviation;
        public double trialClientCpuAverageMsCi95;

        public Condition() {
        }
    }

    public static final class Comparison {
        public int enabledTrials;
        public int disabledTrials;
        public int enabledFrames;
        public int disabledFrames;
        public double averageFpsDelta;
        public double averageFpsDeltaPercent;
        public double onePercentLowDeltaPercent;
        public double pointOnePercentLowDeltaPercent;
        public double frameP99ImprovementPercent;
        public double frameP999ImprovementPercent;
        public double clientCpuAverageImprovementPercent;
        public double clientCpuP99ImprovementPercent;
        public long enabledGcCount;
        public long disabledGcCount;
        public long enabledGcTimeMs;
        public long disabledGcTimeMs;
        public double gcCountImprovementPercent;
        public double gcTimeImprovementPercent;

        public Comparison() {
        }
    }

    public static final class BaselineComparison {
        public String sourceFile;
        public String baselineStartedAt;
        public String matchingRule;
        public Map<String, Object> declaredChanges = new LinkedHashMap<>();
        public double baselineAverageFps;
        public double currentAverageFps;
        public double averageFpsDeltaPercent;
        public double baselineOnePercentLowFps;
        public double currentOnePercentLowFps;
        public double onePercentLowDeltaPercent;
        public double baselineP99Ms;
        public double currentP99Ms;
        public double p99ImprovementPercent;
        public double baselineClientCpuAverageMs;
        public double currentClientCpuAverageMs;
        public double clientCpuImprovementPercent;
        public long baselineGcTimeMs;
        public long currentGcTimeMs;
        public double gcTimeImprovementPercent;

        public BaselineComparison() {
        }
    }

    public static final class Finding {
        public String severity;
        public String title;
        public String detail;

        public Finding(String severity, String title, String detail) {
            this.severity = severity;
            this.title = title;
            this.detail = detail;
        }
    }

    public static final class ReportScreenshot {
        public String label;
        public String capturedAt;
        public String condition;
        public int trial;
        public long observationFrameId;
        public int width;
        public int height;
        public String sha256;
        public String filename;
        public transient byte[] jpegBytes = new byte[0];

        public ReportScreenshot() {
        }
    }

    public static final class ReportArtifacts {
        public String json;
        public String html;
        public String summaryCsv;
        public String frameCsvGzip;
        public String telemetryCsvGzip;
        public List<String> screenshots = new ArrayList<>();

        public ReportArtifacts() {
        }
    }

    public static final class Segment {
        public int order;
        public String name;
        public String phase;
        public int frames;
        public BenchmarkFrameStats frameIntervals;
        public BenchmarkFrameStats clientCpu;
        public BenchmarkFrameStats gpuFrame;
        public int hitchesOver50Ms;
        public double startX;
        public double startZ;
        public double endX;
        public double endZ;

        public Segment() {
        }
    }

    public static final class Hitch {
        public int trial;
        public long frame;
        public double frameMs;
        public String segment;
        public String phase;
        public double x;
        public double y;
        public double z;
        public float yaw;
        public float pitch;
        public double speedBlocksPerSecond;
        public int loadedChunks;
        public int meshQueueDepth;
        public int uploadQueueDepth;
        public String factoryState;

        public Hitch() {
        }
    }

    public record GcSnapshot(long count, long timeMs) {
        public GcSnapshot delta(GcSnapshot earlier) {
            return earlier == null ? this : new GcSnapshot(
                    Math.max(0L, count - earlier.count),
                    Math.max(0L, timeMs - earlier.timeMs)
            );
        }
    }

    public static final class ContextSnapshot {
        public long tick;
        public long maxHeapBytes;
        public long committedHeapBytes;
        public long usedHeapBytes;
        public long clientThreadAllocatedBytes;
        public double clientAllocationMiBPerSecond;
        public int loadedChunks;
        public int renderedChunks;
        public int entityCount;
        public int particleCount;
        public int blockEntityCount;
        public int createEntityCount;
        public int createBlockEntityCount;
        public int createKineticBlockEntities;
        public int createBelts;
        public int createFluidHandlers;
        public int createContraptions;
        public int createTrains;
        public int meshQueueDepth;
        public int uploadQueueDepth;
        public int freeChunkBuffers;
        public double integratedServerMspt;
        public double integratedServerTps;
        public double processCpuLoad;
        public double systemCpuLoad;
        public long processCpuTimeNanos;
        public long committedVirtualMemoryBytes;
        public long gpuTotalMemoryKiB;
        public long gpuAvailableMemoryKiB;
        public String segment;
        public String phase;
        public String factoryState;
        public double speedBlocksPerSecond;
        public float yaw;
        public float pitch;
        public String dimension;
        public String biome;
        public double x;
        public double y;
        public double z;

        public ContextSnapshot() {
        }
    }
}
