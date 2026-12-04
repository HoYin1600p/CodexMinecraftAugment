package com.hoyin1600p.cma.transport;

public record BridgeSettings(
        int port,
        int maxRequestBytes,
        int maxQueueDepth,
        int requestsPerMinute,
        int maxTimeoutTicks,
        int eventHistoryLimit,
        int maxEventWaitMillis,
        int maxArtifactBytes,
        boolean allowMultiplayerControl,
        boolean suppressMouseGrab
) {
    public BridgeSettings(
            int port,
            int maxRequestBytes,
            int maxQueueDepth,
            int requestsPerMinute,
            int maxTimeoutTicks,
            int eventHistoryLimit,
            int maxEventWaitMillis,
            int maxArtifactBytes,
            boolean allowMultiplayerControl
    ) {
        this(
                port,
                maxRequestBytes,
                maxQueueDepth,
                requestsPerMinute,
                maxTimeoutTicks,
                eventHistoryLimit,
                maxEventWaitMillis,
                maxArtifactBytes,
                allowMultiplayerControl,
                false
        );
    }

    public BridgeSettings(
            int port,
            int maxRequestBytes,
            int maxQueueDepth,
            int requestsPerMinute,
            int maxTimeoutTicks,
            boolean allowMultiplayerControl
    ) {
        this(
                port,
                maxRequestBytes,
                maxQueueDepth,
                requestsPerMinute,
                maxTimeoutTicks,
                2048,
                25000,
                67_108_864,
                allowMultiplayerControl,
                false
        );
    }

    public BridgeSettings {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Bridge port must be between 0 and 65535");
        }
        if (maxRequestBytes < 1024 || maxRequestBytes > 1_048_576) {
            throw new IllegalArgumentException("Bridge request limit must be between 1024 and 1048576 bytes");
        }
        if (maxQueueDepth < 1 || maxQueueDepth > 4096) {
            throw new IllegalArgumentException("Bridge queue limit must be between 1 and 4096");
        }
        if (requestsPerMinute < 1 || requestsPerMinute > 10000) {
            throw new IllegalArgumentException("Bridge rate limit must be between 1 and 10000");
        }
        if (maxTimeoutTicks < 1 || maxTimeoutTicks > 1_728_000) {
            throw new IllegalArgumentException("Bridge timeout limit must be between 1 and 1728000 ticks");
        }
        if (eventHistoryLimit < 1 || eventHistoryLimit > 65536) {
            throw new IllegalArgumentException("Bridge event history limit must be between 1 and 65536");
        }
        if (maxEventWaitMillis < 0 || maxEventWaitMillis > 60000) {
            throw new IllegalArgumentException("Bridge event wait must be between 0 and 60000 milliseconds");
        }
        if (maxArtifactBytes < 1 || maxArtifactBytes > 536_870_912) {
            throw new IllegalArgumentException("Bridge artifact limit must be between 1 and 536870912 bytes");
        }
    }
}
