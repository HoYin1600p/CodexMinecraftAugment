package com.hoyin1600p.cma.edition.client;

/** Keeps "Pause on Lost Focus" off so a controlled client keeps running while another window has focus. */
public final class PauseOnLostFocusPolicy {
    public interface Setting {
        boolean enabled();

        void disable();

        void save();
    }

    private PauseOnLostFocusPolicy() {
    }

    /** Returns true when the setting was on and has now been switched off and saved. */
    public static boolean enforce(Setting setting) {
        if (!setting.enabled()) {
            return false;
        }
        setting.disable();
        setting.save();
        return true;
    }
}
