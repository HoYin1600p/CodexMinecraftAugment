package com.hoyin1600p.cma.edition.screens;

import java.util.function.Supplier;

/** Modifier overrides exist only during a bridge GUI dispatch on its client thread. */
public final class ScreenModifiers {
    private static final ThreadLocal<Integer> MASK = new ThreadLocal<>();
    private ScreenModifiers() { }

    public static <T> T with(int mask, Supplier<T> operation) {
        if (mask < 0 || mask > 15) throw new IllegalArgumentException("Modifier mask must be 0..15");
        Integer previous = MASK.get();
        MASK.set(mask);
        try { return operation.get(); }
        finally { if (previous == null) MASK.remove(); else MASK.set(previous); }
    }

    /** Null means normal physical input; unrelated keys are never overridden. */
    public static Boolean keyDown(int key) {
        Integer mask = MASK.get();
        if (mask == null) {
            Integer gestureMask = GesturePointer.modifiers();
            if (gestureMask != null && gestureMask != 0) mask = gestureMask;
        }
        if (mask == null) return null;
        int bit = switch (key) {
            case 340, 344 -> 1;
            case 341, 345 -> 2;
            case 342, 346 -> 4;
            case 343, 347 -> 8;
            default -> 0;
        };
        return bit == 0 ? null : (mask & bit) != 0;
    }
}
