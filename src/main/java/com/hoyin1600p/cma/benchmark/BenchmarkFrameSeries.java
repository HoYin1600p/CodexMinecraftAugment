package com.hoyin1600p.cma.benchmark;

import java.util.Arrays;

final class BenchmarkFrameSeries {
    private long[] intervalsNanos;
    private long[] cpuNanos;
    private int size;

    BenchmarkFrameSeries(int expectedFrames) {
        int capacity = Math.max(1024, expectedFrames);
        intervalsNanos = new long[capacity];
        cpuNanos = new long[capacity];
    }

    void add(long intervalNanos, long frameCpuNanos) {
        if (intervalNanos <= 0L || frameCpuNanos < 0L) return;
        ensureCapacity(size + 1);
        intervalsNanos[size] = intervalNanos;
        cpuNanos[size] = frameCpuNanos;
        size++;
    }

    int size() {
        return size;
    }

    long[] intervals() {
        return Arrays.copyOf(intervalsNanos, size);
    }

    long[] cpuTimes() {
        return Arrays.copyOf(cpuNanos, size);
    }

    private void ensureCapacity(int required) {
        if (required <= intervalsNanos.length) return;
        int capacity = Math.max(required, intervalsNanos.length + intervalsNanos.length / 2);
        intervalsNanos = Arrays.copyOf(intervalsNanos, capacity);
        cpuNanos = Arrays.copyOf(cpuNanos, capacity);
    }
}
