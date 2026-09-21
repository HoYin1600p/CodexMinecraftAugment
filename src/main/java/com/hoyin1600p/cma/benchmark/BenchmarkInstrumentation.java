package com.hoyin1600p.cma.benchmark;

import net.minecraft.client.renderer.RenderType;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dormant counters fed by narrow Minecraft mixins while a native benchmark is active.
 * Counters are cumulative so a trial can take cheap before/after snapshots.
 */
public final class BenchmarkInstrumentation {
    private static volatile boolean active;
    private static final AtomicLong inboundPackets = new AtomicLong();
    private static final AtomicLong outboundPackets = new AtomicLong();
    private static final AtomicLong chunkPackets = new AtomicLong();
    private static final AtomicLong chunkPacketNanos = new AtomicLong();
    private static final AtomicLong forgottenChunks = new AtomicLong();
    private static final AtomicLong lightUpdates = new AtomicLong();
    private static final AtomicLong meshScheduled = new AtomicLong();
    private static final AtomicLong uploadsQueued = new AtomicLong();
    private static final AtomicLong uploadsCompleted = new AtomicLong();
    private static final AtomicLong chunksRenderReady = new AtomicLong();
    private static final AtomicLong clientTicks = new AtomicLong();
    private static final AtomicLong clientTickNanos = new AtomicLong();
    private static final AtomicLong solidLayerCalls = new AtomicLong();
    private static final AtomicLong solidLayerNanos = new AtomicLong();
    private static final AtomicLong translucentLayerCalls = new AtomicLong();
    private static final AtomicLong translucentLayerNanos = new AtomicLong();
    private static final AtomicLong entityCalls = new AtomicLong();
    private static final AtomicLong entityNanos = new AtomicLong();
    private static final AtomicLong blockEntityCalls = new AtomicLong();
    private static final AtomicLong blockEntityNanos = new AtomicLong();
    private static final AtomicLong particlePasses = new AtomicLong();
    private static final AtomicLong particleNanos = new AtomicLong();

    private static final ThreadLocal<Long> chunkPacketStart = ThreadLocal.withInitial(() -> 0L);
    private static final ThreadLocal<Long> clientTickStart = ThreadLocal.withInitial(() -> 0L);
    private static final ThreadLocal<Long> layerStart = ThreadLocal.withInitial(() -> 0L);
    private static final ThreadLocal<Boolean> translucentLayer = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Long> entityStart = ThreadLocal.withInitial(() -> 0L);
    private static final ThreadLocal<Long> blockEntityStart = ThreadLocal.withInitial(() -> 0L);
    private static final ThreadLocal<Long> particleStart = ThreadLocal.withInitial(() -> 0L);

    private BenchmarkInstrumentation() {
    }

    public static void setActive(boolean enabled) {
        active = enabled;
        if (!enabled) {
            chunkPacketStart.remove();
            clientTickStart.remove();
            layerStart.remove();
            translucentLayer.remove();
            entityStart.remove();
            blockEntityStart.remove();
            particleStart.remove();
        }
    }

    public static boolean active() {
        return active;
    }

    public static Snapshot snapshot() {
        return new Snapshot(
                inboundPackets.get(), outboundPackets.get(), chunkPackets.get(), chunkPacketNanos.get(),
                forgottenChunks.get(), lightUpdates.get(), meshScheduled.get(), uploadsQueued.get(),
                uploadsCompleted.get(), chunksRenderReady.get(), clientTicks.get(), clientTickNanos.get(),
                solidLayerCalls.get(), solidLayerNanos.get(), translucentLayerCalls.get(),
                translucentLayerNanos.get(), entityCalls.get(), entityNanos.get(), blockEntityCalls.get(),
                blockEntityNanos.get(), particlePasses.get(), particleNanos.get()
        );
    }

    public static void packetInbound() { if (active) inboundPackets.incrementAndGet(); }
    public static void packetOutbound() { if (active) outboundPackets.incrementAndGet(); }
    public static void chunkPacketStart() { if (active) chunkPacketStart.set(System.nanoTime()); }
    public static void chunkPacketEnd() {
        if (!active) return;
        long start = chunkPacketStart.get();
        if (start > 0L) {
            chunkPackets.incrementAndGet();
            chunkPacketNanos.addAndGet(Math.max(0L, System.nanoTime() - start));
            chunkPacketStart.set(0L);
        }
    }
    public static void chunkForgotten() { if (active) forgottenChunks.incrementAndGet(); }
    public static void lightUpdated() { if (active) lightUpdates.incrementAndGet(); }
    public static void meshScheduled() { if (active) meshScheduled.incrementAndGet(); }
    public static void uploadQueued() { if (active) uploadsQueued.incrementAndGet(); }
    public static void uploadCompleted() { if (active) uploadsCompleted.incrementAndGet(); }
    public static void chunkRenderReady() { if (active) chunksRenderReady.incrementAndGet(); }

    public static void clientTickStart() { if (active) clientTickStart.set(System.nanoTime()); }
    public static void clientTickEnd() {
        if (!active) return;
        long start = clientTickStart.get();
        if (start > 0L) {
            clientTicks.incrementAndGet();
            clientTickNanos.addAndGet(Math.max(0L, System.nanoTime() - start));
            clientTickStart.set(0L);
        }
    }

    public static void renderLayerStart(RenderType type) {
        if (!active) return;
        layerStart.set(System.nanoTime());
        translucentLayer.set(type == RenderType.translucent());
    }

    public static void renderLayerEnd() {
        if (!active) return;
        long start = layerStart.get();
        if (start <= 0L) return;
        long elapsed = Math.max(0L, System.nanoTime() - start);
        if (translucentLayer.get()) {
            translucentLayerCalls.incrementAndGet();
            translucentLayerNanos.addAndGet(elapsed);
        } else {
            solidLayerCalls.incrementAndGet();
            solidLayerNanos.addAndGet(elapsed);
        }
        layerStart.set(0L);
    }

    public static void entityStart() { if (active) entityStart.set(System.nanoTime()); }
    public static void entityEnd() { finish(entityStart, entityCalls, entityNanos); }
    public static void blockEntityStart() { if (active) blockEntityStart.set(System.nanoTime()); }
    public static void blockEntityEnd() { finish(blockEntityStart, blockEntityCalls, blockEntityNanos); }
    public static void particleStart() { if (active) particleStart.set(System.nanoTime()); }
    public static void particleEnd() { finish(particleStart, particlePasses, particleNanos); }

    private static void finish(ThreadLocal<Long> startHolder, AtomicLong calls, AtomicLong nanos) {
        if (!active) return;
        long start = startHolder.get();
        if (start > 0L) {
            calls.incrementAndGet();
            nanos.addAndGet(Math.max(0L, System.nanoTime() - start));
            startHolder.set(0L);
        }
    }

    public record Snapshot(
            long inboundPackets, long outboundPackets,
            long chunkPackets, long chunkPacketNanos, long forgottenChunks, long lightUpdates,
            long meshScheduled, long uploadsQueued, long uploadsCompleted, long chunksRenderReady,
            long clientTicks, long clientTickNanos,
            long solidLayerCalls, long solidLayerNanos,
            long translucentLayerCalls, long translucentLayerNanos,
            long entityCalls, long entityNanos,
            long blockEntityCalls, long blockEntityNanos,
            long particlePasses, long particleNanos
    ) {
        public Snapshot delta(Snapshot earlier) {
            if (earlier == null) return this;
            return new Snapshot(
                    nonnegative(inboundPackets - earlier.inboundPackets), nonnegative(outboundPackets - earlier.outboundPackets),
                    nonnegative(chunkPackets - earlier.chunkPackets), nonnegative(chunkPacketNanos - earlier.chunkPacketNanos),
                    nonnegative(forgottenChunks - earlier.forgottenChunks), nonnegative(lightUpdates - earlier.lightUpdates),
                    nonnegative(meshScheduled - earlier.meshScheduled), nonnegative(uploadsQueued - earlier.uploadsQueued),
                    nonnegative(uploadsCompleted - earlier.uploadsCompleted), nonnegative(chunksRenderReady - earlier.chunksRenderReady),
                    nonnegative(clientTicks - earlier.clientTicks), nonnegative(clientTickNanos - earlier.clientTickNanos),
                    nonnegative(solidLayerCalls - earlier.solidLayerCalls), nonnegative(solidLayerNanos - earlier.solidLayerNanos),
                    nonnegative(translucentLayerCalls - earlier.translucentLayerCalls),
                    nonnegative(translucentLayerNanos - earlier.translucentLayerNanos),
                    nonnegative(entityCalls - earlier.entityCalls), nonnegative(entityNanos - earlier.entityNanos),
                    nonnegative(blockEntityCalls - earlier.blockEntityCalls),
                    nonnegative(blockEntityNanos - earlier.blockEntityNanos),
                    nonnegative(particlePasses - earlier.particlePasses), nonnegative(particleNanos - earlier.particleNanos)
            );
        }

        public Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("inboundPackets", inboundPackets);
            out.put("outboundPackets", outboundPackets);
            out.put("chunkPackets", chunkPackets);
            out.put("chunkPacketProcessingMs", millis(chunkPacketNanos));
            out.put("forgottenChunks", forgottenChunks);
            out.put("lightUpdates", lightUpdates);
            out.put("meshScheduled", meshScheduled);
            out.put("uploadsQueued", uploadsQueued);
            out.put("uploadsCompleted", uploadsCompleted);
            out.put("chunksRenderReady", chunksRenderReady);
            out.put("clientTickAverageMs", clientTicks == 0L ? 0.0D : millis(clientTickNanos) / clientTicks);
            out.put("solidLayerMs", millis(solidLayerNanos));
            out.put("translucentLayerMs", millis(translucentLayerNanos));
            out.put("entityRenderMs", millis(entityNanos));
            out.put("entityRenderCalls", entityCalls);
            out.put("blockEntityRenderMs", millis(blockEntityNanos));
            out.put("blockEntityRenderCalls", blockEntityCalls);
            out.put("particleRenderMs", millis(particleNanos));
            out.put("particlePasses", particlePasses);
            Map<String, String> availability = new LinkedHashMap<>();
            availability.put("networkInbound", inboundPackets > 0 ? "observed" : "not_observed");
            availability.put("networkOutbound", outboundPackets > 0 ? "observed" : "not_observed");
            availability.put("chunkPacketProcessing", chunkPackets > 0 ? "observed" : "not_observed");
            availability.put("meshScheduling", meshScheduled > 0 ? "observed" : "not_observed");
            availability.put("uploadsQueued", uploadsQueued > 0 ? "observed" : "not_observed");
            availability.put("uploadsCompleted", uploadsCompleted > 0 ? "observed" : "not_observed");
            availability.put("chunksRenderReady", chunksRenderReady > 0 ? "observed" : "not_observed");
            availability.put("clientTickTime", clientTicks > 0 ? "observed" : "not_observed");
            availability.put("solidLayer", solidLayerCalls > 0 ? "observed" : "not_observed");
            availability.put("translucentLayer", translucentLayerCalls > 0 ? "observed" : "not_observed");
            availability.put("entityRender", entityCalls > 0 ? "observed" : "not_observed");
            availability.put("blockEntityRender", blockEntityCalls > 0 ? "observed" : "not_observed");
            availability.put("particleRender", particlePasses > 0 ? "observed" : "not_observed");
            out.put("availability", availability);
            out.put("unobservedMeaning", "No hook event in this trial: either no workload or unavailable/replaced instrumentation; do not interpret as measured zero");
            if (inboundPackets == 0) out.put("inboundPackets", null);
            if (outboundPackets == 0) out.put("outboundPackets", null);
            if (chunkPackets == 0) { out.put("chunkPackets", null); out.put("chunkPacketProcessingMs", null); }
            if (meshScheduled == 0) out.put("meshScheduled", null);
            if (uploadsQueued == 0) out.put("uploadsQueued", null);
            if (uploadsCompleted == 0) out.put("uploadsCompleted", null);
            if (chunksRenderReady == 0) out.put("chunksRenderReady", null);
            if (clientTicks == 0) out.put("clientTickAverageMs", null);
            if (solidLayerCalls == 0) out.put("solidLayerMs", null);
            if (translucentLayerCalls == 0) out.put("translucentLayerMs", null);
            if (entityCalls == 0) out.put("entityRenderMs", null);
            if (blockEntityCalls == 0) out.put("blockEntityRenderMs", null);
            if (particlePasses == 0) out.put("particleRenderMs", null);
            return out;
        }

        private static long nonnegative(long value) { return Math.max(0L, value); }
        private static double millis(long nanos) { return nanos / 1_000_000.0D; }
    }
}
