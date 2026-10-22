package com.hoyin1600p.cma.edition.input;

public record MouseButtonEvent(double x, double y, MouseButtonInfo buttonInfo) {
    public int button() { return buttonInfo.button(); }
}
