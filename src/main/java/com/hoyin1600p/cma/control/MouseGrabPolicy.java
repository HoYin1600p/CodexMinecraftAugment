package com.hoyin1600p.cma.control;

/**
 * Policy deciding when CMA suppresses native OS mouse grab and cursor warping so hidden
 * or background test clients never trap or teleport the user's physical mouse cursor.
 */
public final class MouseGrabPolicy {
    public static final String SYSTEM_PROPERTY = "cma.suppressMouseGrab";

    private static volatile boolean configuredSuppress;
    private static volatile boolean bridgeArmed;

    private MouseGrabPolicy() {
    }

    public static void configure(boolean suppressMouseGrab) {
        configuredSuppress = suppressMouseGrab;
    }

    public static void setBridgeArmed(boolean armed) {
        bridgeArmed = armed;
    }

    public static boolean configuredSuppress() {
        return configuredSuppress;
    }

    public static boolean bridgeArmed() {
        return bridgeArmed;
    }

    /**
     * Evaluates whether native OS mouse grab / cursor warping must be suppressed.
     *
     * <ol>
     *   <li>Explicit JVM override ({@code -Dcma.suppressMouseGrab=true|false}) takes precedence.</li>
     *   <li>Explicit config ({@code [bridge] suppressMouseGrab = true}) or active background isolation suppresses always.</li>
     *   <li>When the CMA bridge is armed and the Minecraft window is unfocused/hidden, mouse grab is suppressed.</li>
     * </ol>
     */
    public static boolean shouldSuppress(
            boolean configured,
            boolean armed,
            boolean windowFocused,
            boolean isolated,
            String systemPropertyValue
    ) {
        if (systemPropertyValue != null && !systemPropertyValue.isBlank()) {
            String trimmed = systemPropertyValue.trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return true;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return false;
            }
        }
        if (configured || isolated) {
            return true;
        }
        return armed && !windowFocused;
    }

    public static boolean shouldSuppress(boolean windowFocused, boolean isolated) {
        return shouldSuppress(
                configuredSuppress,
                bridgeArmed,
                windowFocused,
                isolated,
                System.getProperty(SYSTEM_PROPERTY)
        );
    }

    public static void resetForTests() {
        configuredSuppress = false;
        bridgeArmed = false;
    }
}
