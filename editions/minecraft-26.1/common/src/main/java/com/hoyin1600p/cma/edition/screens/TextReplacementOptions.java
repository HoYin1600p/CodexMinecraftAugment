package com.hoyin1600p.cma.edition.screens;

public record TextReplacementOptions(String text, long screenEpoch, Integer x, Integer y) {
    public TextReplacementOptions {
        if (text == null || text.length() > 4096) throw new IllegalArgumentException("Text must contain at most 4096 characters");
        if (screenEpoch < 0) throw new IllegalArgumentException("screenEpoch must be non-negative");
        if ((x == null) != (y == null)) throw new IllegalArgumentException("Specify both x and y, or neither");
        if (x != null && (x < 0 || y < 0)) throw new IllegalArgumentException("GUI coordinates must be non-negative");
    }
}
