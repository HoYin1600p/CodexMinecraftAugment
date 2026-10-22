package com.hoyin1600p.cma.edition.screens;

import java.util.function.BooleanSupplier;

/** Scoped virtual GUI pointer; the host cursor and native mouse button state are untouched. */
public final class GesturePointer implements AutoCloseable {
    private static GesturePointer active;
    private final GuiGesture.Point point;
    private final int modifiers;
    private final BooleanSupplier valid;

    private GesturePointer(GuiGesture.Point point, int modifiers, BooleanSupplier valid) {
        this.point = point;
        this.modifiers = modifiers;
        this.valid = valid;
    }

    public static GesturePointer acquire(GuiGesture.Point point, int modifiers, BooleanSupplier valid) {
        GesturePointer pointer = new GesturePointer(point, modifiers, valid);
        active = pointer;
        return pointer;
    }

    private static GesturePointer current() {
        GesturePointer pointer = active;
        if (pointer != null && !pointer.valid.getAsBoolean()) {
            pointer.close();
            return null;
        }
        return pointer;
    }

    public static GuiGesture.Point point() {
        GesturePointer pointer = current();
        return pointer == null ? null : pointer.point;
    }

    public static Integer modifiers() {
        GesturePointer pointer = current();
        return pointer == null ? null : pointer.modifiers;
    }

    @Override public void close() {
        if (active == this) active = null;
    }
}
