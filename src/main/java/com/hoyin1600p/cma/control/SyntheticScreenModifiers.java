package com.hoyin1600p.cma.control;

import java.util.function.Supplier;

public final class SyntheticScreenModifiers {
    public static final int SHIFT = 0x1;
    public static final int CONTROL = 0x2;
    public static final int ALT = 0x4;
    public static final int SUPER = 0x8;
    public static final int ALL = SHIFT | CONTROL | ALT | SUPER;

    private static final ThreadLocal<Integer> ACTIVE = ThreadLocal.withInitial(() -> 0);

    private SyntheticScreenModifiers() {
    }

    public static boolean shiftDown() {
        return (ACTIVE.get() & SHIFT) != 0;
    }

    public static boolean controlDown() {
        return (ACTIVE.get() & CONTROL) != 0;
    }

    public static boolean altDown() {
        return (ACTIVE.get() & ALT) != 0;
    }

    public static <T> T withModifiers(int modifiers, Supplier<T> operation) {
        if ((modifiers & ~ALL) != 0) {
            throw new IllegalArgumentException("Unsupported GLFW modifier mask: " + modifiers);
        }
        int previous = ACTIVE.get();
        ACTIVE.set(previous | modifiers);
        try {
            return operation.get();
        } finally {
            if (previous == 0) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(previous);
            }
        }
    }
}
