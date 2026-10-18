package com.hoyin1600p.cma.replay;

import java.util.ArrayList;
import java.util.List;

/**
 * Mirrors ReplayMod's overlay speed slider: slider index {@code i} selects {@code (i + 1) / 10} for the first nine
 * steps (0.1x to 0.9x) and {@code 1 + 0.25 * (i - 9)} after that.
 */
public final class ReplaySpeeds {
    private static final double TOLERANCE = 1e-9;

    private ReplaySpeeds() {
    }

    public static double speedForIndex(int index) {
        int value = index + 1;
        return value <= 9 ? value / 10d : 1 + 0.25d * (value - 10);
    }

    public static List<Double> speeds(int steps) {
        List<Double> speeds = new ArrayList<>(steps);
        for (int index = 0; index < steps; index++) {
            speeds.add(speedForIndex(index));
        }
        return speeds;
    }

    public static int indexForSpeed(double speed, int steps) {
        for (int index = 0; index < steps; index++) {
            if (Math.abs(speedForIndex(index) - speed) < TOLERANCE) {
                return index;
            }
        }
        throw new IllegalArgumentException("speed " + speed + " is not a ReplayMod slider step; valid speeds: "
                + speeds(steps));
    }
}
