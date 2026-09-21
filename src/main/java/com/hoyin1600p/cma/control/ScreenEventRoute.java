package com.hoyin1600p.cma.control;

import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

final class ScreenEventRoute {
    private ScreenEventRoute() { }
    static boolean dispatch(BooleanSupplier pre, BooleanSupplier screen, BooleanSupplier post) {
        return pre.getAsBoolean() || screen.getAsBoolean() || post.getAsBoolean();
    }
    static boolean mouse(BooleanSupplier pre, BooleanSupplier screen, UnaryOperator<Boolean> post) {
        return pre.getAsBoolean() || post.apply(screen.getAsBoolean());
    }
}
