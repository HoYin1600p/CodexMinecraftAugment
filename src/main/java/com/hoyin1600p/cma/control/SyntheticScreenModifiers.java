package com.hoyin1600p.cma.control;

import java.util.function.Supplier;

public final class SyntheticScreenModifiers {
    public static final int SHIFT = 0x1;
    public static final int CONTROL = 0x2;
    public static final int ALT = 0x4;
    public static final int SUPER = 0x8;
    public static final int ALL = SHIFT | CONTROL | ALT | SUPER;

    private static final ThreadLocal<Integer> ACTIVE = new ThreadLocal<>();

    private SyntheticScreenModifiers() {
    }

    public static boolean shiftDown() {
        return (mask() & SHIFT) != 0;
    }

    public static boolean controlDown() {
        return (mask() & CONTROL) != 0;
    }

    public static boolean altDown() {
        return (mask() & ALT) != 0;
    }

    private static int mask() {
        Integer active = ACTIVE.get();
        return (active == null ? 0 : active) | RenderHoverLease.modifiers();
    }

    public static boolean overridesModifiers() {
        return ACTIVE.get() != null || RenderHoverLease.hasOverride();
    }

    /** Null means leave native polling untouched. Only modifier keys are overridden. */
    public static Boolean keyDownOverride(int key) {
        if (!overridesModifiers()) return null;
        int bit = switch (key) {
            case 340, 344 -> SHIFT;
            case 341, 345 -> CONTROL;
            case 342, 346 -> ALT;
            case 343, 347 -> SUPER;
            default -> 0;
        };
        return bit == 0 ? null : (mask() & bit) != 0;
    }

    public static <T> T withModifiers(int modifiers, Supplier<T> operation) {
        if ((modifiers & ~ALL) != 0) {
            throw new IllegalArgumentException("Unsupported GLFW modifier mask: " + modifiers);
        }
        Integer previous = ACTIVE.get();
        ACTIVE.set((previous == null ? 0 : previous) | modifiers);
        try {
            return operation.get();
        } finally {
            if (previous == null) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(previous);
            }
        }
    }
}
