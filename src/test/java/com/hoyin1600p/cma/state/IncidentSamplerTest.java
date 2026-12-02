package com.hoyin1600p.cma.state;

import net.minecraft.network.chat.TextComponent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IncidentSamplerTest {
    @Test
    void disconnectTextIsEmptyWhenNoScreenIsOpen() {
        assertEquals("", IncidentSampler.disconnectText(null));
    }

    @Test
    void disconnectFormattingHandlesNullTitleAndReasonWithoutThrowing() {
        assertEquals(": ", IncidentSampler.formatDisconnect(null, null));
        assertEquals("Disconnected: ", IncidentSampler.formatDisconnect(new TextComponent("Disconnected"), null));
        assertEquals(": Timed out", IncidentSampler.formatDisconnect(null, new TextComponent("Timed out")));
        assertEquals("Disconnected: Timed out",
                IncidentSampler.formatDisconnect(new TextComponent("Disconnected"), new TextComponent("Timed out")));
    }

    @Test
    void modMismatchFormattingHandlesNullTitleWithoutThrowing() {
        assertEquals(": the server and client mods do not match", IncidentSampler.formatModMismatch(null));
        assertEquals("Mismatch: the server and client mods do not match",
                IncidentSampler.formatModMismatch(new TextComponent("Mismatch")));
    }
}
