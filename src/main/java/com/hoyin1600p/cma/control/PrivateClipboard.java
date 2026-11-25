package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.api.*;
import java.util.Map;

/** The clipboard Minecraft sees while CMA owns input, or from clipboard.set until the bridge disarms: filled by clipboard.set or the game's own copy buttons, never shared with the host. */
public final class PrivateClipboard {
    public static final int MAXIMUM_LENGTH = 32767;
    private static volatile String text = "";
    private static volatile boolean agentOwned;
    private PrivateClipboard() { }
    public static String text() { return text; }
    public static boolean active() { return agentOwned || BackgroundInput.isolated(); }
    public static void endAgentOwnership() { agentOwned = false; text = ""; }
    public static void storeFromGame(String value) { text = value == null ? "" : truncate(value); }
    private static String truncate(String value) { return value.length() > MAXIMUM_LENGTH ? value.substring(0, MAXIMUM_LENGTH) : value; }

    public static ControlAction set(String value) {
        if (value.length() > MAXIMUM_LENGTH) throw new IllegalArgumentException("Clipboard text exceeds " + MAXIMUM_LENGTH + " characters");
        return new ControlAction() {
            public String type() { return "clipboard_set"; }
            public String describe() { return "Put text on the private in-game clipboard (host clipboard untouched)"; }
            public ActionExecution start(ControlContext context) {
                text = value;
                agentOwned = true;
                return tick -> ActionOutcome.success("Private clipboard set", Map.of("dispatch", "completed", "length", value.length(),
                        "verification", "screens read and copy into this private clipboard until the bridge disarms; the host clipboard is untouched"));
            }
        };
    }

    public static ControlAction get() {
        return new ControlAction() {
            public String type() { return "clipboard_get"; }
            public String describe() { return "Read the private in-game clipboard (what the game copied while CMA owned input)"; }
            public ActionExecution start(ControlContext context) {
                String current = text;
                return tick -> ActionOutcome.success("Private clipboard read", Map.of("text", current, "length", current.length(), "active", active(), "isolated", BackgroundInput.isolated()));
            }
        };
    }
}
