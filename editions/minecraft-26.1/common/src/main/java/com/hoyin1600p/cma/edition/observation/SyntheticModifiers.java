package com.hoyin1600p.cma.edition.observation;

import java.util.function.Supplier;

/** Overrides only public Minecraft modifier and mouse-coordinate helpers on the owning thread. */
public final class SyntheticModifiers {
    private static final ThreadLocal<State> CURRENT = new ThreadLocal<>();

    private SyntheticModifiers() {
    }

    public static Integer modifiers() {
        State state = CURRENT.get();
        return state == null ? null : state.modifiers;
    }

    public static Double windowX() {
        State state = CURRENT.get();
        return state == null ? null : state.windowX;
    }

    public static Double windowY() {
        State state = CURRENT.get();
        return state == null ? null : state.windowY;
    }

    public static boolean active() {
        State state = CURRENT.get();
        return state != null && state.windowX != null && state.windowY != null;
    }

    public static Scope hover(int modifiers, double windowX, double windowY) {
        return new Scope(new State(modifiers, windowX, windowY));
    }

    @SuppressWarnings("try") // the scope is held only for its close(), which restores the previous modifiers
    public static <T> T withModifiers(int modifiers, Supplier<T> operation) {
        try (Scope ignored = new Scope(new State(modifiers, null, null))) {
            return operation.get();
        }
    }

    private record State(int modifiers, Double windowX, Double windowY) {
    }

    public static final class Scope implements AutoCloseable {
        private final State previous;
        private boolean closed;

        private Scope(State state) {
            previous = CURRENT.get();
            CURRENT.set(state);
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }
}
