package com.hoyin1600p.cma.edition.observation;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

/** Render-thread frame samples and worker-thread scene evidence, without Minecraft dependencies. */
public final class FrameHealth {
    private long previousFrameNanos;
    private long frameSequence;
    private double lastMilliseconds;
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private String previousScene = "";
    private String previousPose = "";
    private int frozenObservations;

    public synchronized void frameCompleted(long nowNanos) {
        if (previousFrameNanos != 0 && nowNanos > previousFrameNanos) {
            lastMilliseconds = (nowNanos - previousFrameNanos) / 1_000_000.0;
            frameSequence++;
            samples.addLast(new Sample(frameSequence, lastMilliseconds));
            if (samples.size() > 1200) samples.removeFirst();
        }
        previousFrameNanos = nowNanos;
    }

    public synchronized Sample sample() {
        return new Sample(frameSequence, lastMilliseconds);
    }

    public synchronized List<Sample> samplesAfter(long sequence) {
        return samples.stream().filter(sample -> sample.sequence() > sequence).toList();
    }

    public synchronized void observation(String scene, String pose) {
        if (!previousPose.isEmpty() && !pose.equals(previousPose) && !scene.isBlank() && scene.equals(previousScene)) {
            frozenObservations++;
        } else if (!scene.equals(previousScene)) {
            frozenObservations = 0;
        }
        previousScene = scene;
        previousPose = pose;
    }

    public synchronized int frozenObservations() {
        return frozenObservations;
    }

    public static String pose(boolean present, String dimension, double x, double y, double z, float yaw, float pitch) {
        if (!present) return "none";
        return String.format(Locale.ROOT, "%s:%.3f:%.3f:%.3f:%.2f:%.2f", dimension, x, y, z, yaw, pitch);
    }

    public synchronized void resetScene() {
        previousScene = "";
        previousPose = "";
        frozenObservations = 0;
    }

    public record Sample(long sequence, double milliseconds) {
    }
}
