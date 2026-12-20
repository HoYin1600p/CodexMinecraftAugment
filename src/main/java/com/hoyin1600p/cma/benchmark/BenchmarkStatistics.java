package com.hoyin1600p.cma.benchmark;

public final class BenchmarkStatistics {
    private BenchmarkStatistics() { }

    /** Two-sided 95% Student-t critical value for the actual integer degrees of freedom. */
    public static double critical95(int degreesOfFreedom) {
        if (degreesOfFreedom < 1) throw new IllegalArgumentException("Positive degrees of freedom required");
        double low = 0, high = 32;
        for (int iteration = 0; iteration < 64; iteration++) {
            double middle = (low + high) / 2;
            double theta = Math.atan(middle / Math.sqrt(degreesOfFreedom));
            // t=sqrt(df)*tan(theta) transforms the density into cos(theta)^(df-1).
            double mass = cosineIntegral(degreesOfFreedom - 1, theta)
                    / cosineIntegral(degreesOfFreedom - 1, Math.PI / 2);
            if (mass < 0.95) low = middle; else high = middle;
        }
        return (low + high) / 2;
    }

    private static double cosineIntegral(int power, double theta) {
        double value = power % 2 == 0 ? theta : Math.sin(theta);
        double sine = Math.sin(theta), cosine = Math.cos(theta);
        for (int n = power % 2 == 0 ? 2 : 3; n <= power; n += 2) {
            value = sine * Math.pow(cosine, n - 1) / n + (n - 1.0) / n * value;
        }
        return value;
    }
}
