package com.hoyin1600p.cma.benchmark;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Non-blocking OpenGL elapsed-time queries. Unsupported or occupied query targets are skipped. */
public final class BenchmarkGpuTimer {
    private static final int MAX_PENDING = 12;

    private final Deque<Pending> pending = new ArrayDeque<>();
    private final List<Long> completed = new ArrayList<>();
    private final Map<Long, Long> byFrame = new LinkedHashMap<>();
    private long activeFrame;
    private final Map<String, List<Long>> bySegment = new LinkedHashMap<>();
    private boolean supported;
    private boolean queryOpen;
    private int activeQuery;
    private String activeSegment = "unknown";
    private String unavailableReason = "not initialized";

    public BenchmarkGpuTimer() {
    }

    public void begin() {
        begin(true);
    }

    public void begin(boolean openGlContextAvailable) {
        begin(openGlContextAvailable, "OpenGL context unavailable");
    }

    public void begin(boolean openGlContextAvailable, String unavailableReason) {
        if (!openGlContextAvailable) {
            supported = false;
            this.unavailableReason = unavailableReason == null || unavailableReason.isBlank()
                    ? "OpenGL context unavailable" : unavailableReason;
            return;
        }
        try {
            supported = GL.getCapabilities().OpenGL33 || GL.getCapabilities().GL_ARB_timer_query;
            this.unavailableReason = supported ? "" : "GL_ARB_timer_query/OpenGL 3.3 is unavailable";
        } catch (RuntimeException exception) {
            supported = false;
            this.unavailableReason = exception.getClass().getSimpleName();
        }
    }

    public void frameStart(long frame, String segment) {
        poll();
        if (!supported || queryOpen || pending.size() >= MAX_PENDING) return;
        try {
            if (GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) != 0) {
                unavailableReason = "another GL_TIME_ELAPSED query is active";
                return;
            }
            activeQuery = GL15.glGenQueries();
            GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, activeQuery);
            activeSegment = segment == null || segment.isBlank() ? "unknown" : segment;
            activeFrame = frame;
            queryOpen = true;
        } catch (RuntimeException exception) {
            disable(exception);
        }
    }

    public void frameEnd() {
        if (!supported || !queryOpen) return;
        try {
            GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
            pending.addLast(new Pending(activeQuery, activeSegment, activeFrame));
            activeQuery = 0;
            queryOpen = false;
            poll();
        } catch (RuntimeException exception) {
            disable(exception);
        }
    }

    public Result finish() {
        if (queryOpen) {
            try {
                GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                pending.addLast(new Pending(activeQuery, activeSegment, activeFrame));
            } catch (RuntimeException ignored) {
                // Best-effort cleanup if the GL context is already torn down.
            }
            activeQuery = 0;
            queryOpen = false;
        }
        poll();
        for (Pending item : pending) delete(item.id);
        pending.clear();
        return new Result(supported, unavailableReason, toArray(completed), segmentArrays(), Map.copyOf(byFrame));
    }

    private void poll() {
        if (!supported) return;
        while (!pending.isEmpty()) {
            Pending item = pending.peekFirst();
            try {
                if (GL15.glGetQueryObjecti(item.id, GL15.GL_QUERY_RESULT_AVAILABLE) == GL11.GL_FALSE) return;
                long nanos = Math.max(0L, GL33.glGetQueryObjecti64(item.id, GL15.GL_QUERY_RESULT));
                completed.add(nanos);
                byFrame.put(item.frame, nanos);
                bySegment.computeIfAbsent(item.segment, ignored -> new ArrayList<>()).add(nanos);
                pending.removeFirst();
                delete(item.id);
            } catch (RuntimeException exception) {
                disable(exception);
                return;
            }
        }
    }

    private void disable(RuntimeException exception) {
        supported = false;
        unavailableReason = exception.getClass().getSimpleName() + ": " + String.valueOf(exception.getMessage());
        if (activeQuery != 0) delete(activeQuery);
        activeQuery = 0;
        queryOpen = false;
        for (Pending item : pending) delete(item.id);
        pending.clear();
    }

    private static void delete(int id) {
        if (id == 0) return;
        try {
            GL15.glDeleteQueries(id);
        } catch (RuntimeException ignored) {
            // Best-effort OpenGL query cleanup during teardown.
        }
    }

    private Map<String, long[]> segmentArrays() {
        Map<String, long[]> out = new LinkedHashMap<>();
        bySegment.forEach((segment, values) -> out.put(segment, toArray(values)));
        return out;
    }

    private static long[] toArray(List<Long> values) {
        long[] out = new long[values.size()];
        for (int index = 0; index < values.size(); index++) out[index] = values.get(index);
        return out;
    }

    public record Result(boolean supported, String unavailableReason, long[] nanos, Map<String, long[]> bySegment,
                  Map<Long, Long> byFrame) {
        public Result(boolean supported, String unavailableReason, long[] nanos, Map<String, long[]> bySegment) {
            this(supported, unavailableReason, nanos, bySegment, Map.of());
        }
        public long[] aligned(int count) {
            long[] aligned = new long[count];
            java.util.Arrays.fill(aligned, -1L);
            byFrame.forEach((frame, nanos) -> { if (frame >= 0 && frame < count) aligned[frame.intValue()] = nanos; });
            return aligned;
        }
    }

    private record Pending(int id, String segment, long frame) {
    }
}
