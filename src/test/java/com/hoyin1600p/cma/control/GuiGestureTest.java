package com.hoyin1600p.cma.control;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class GuiGestureTest {
    private GuiGesture parse(String fields) {return GuiGesture.parse(JsonParser.parseString("{\"kind\":\"drag\",\"screenEpoch\":1,\"points\":[{\"x\":1,\"y\":2},{\"x\":3,\"y\":4}]"+fields+"}").getAsJsonObject());}
    @Test void validDragHasBoundedDuration() {assertEquals(2,parse("").ticks());}
    @Test void invalidBoundsRejected() {
        assertThrows(IllegalArgumentException.class,()->parse(",\"ticks\":41"));
        assertThrows(IllegalArgumentException.class,()->parse(",\"modifiers\":8"));
        assertThrows(IllegalArgumentException.class,()->parse(",\"button\":-1"));
        assertThrows(IllegalArgumentException.class,()->parse(",\"unknown\":1"));
    }
    @Test void backgroundActionsAreAllowlistedNotDefaultAllowed() {
        assertTrue(BackgroundCapabilities.allows("input.pulse"));
        assertTrue(BackgroundCapabilities.allows("screen.respawn"));
        for(var name:new String[]{"input.apply","key.press","benchmark.run","client.fullscreen","new.unknown.action"}) assertFalse(BackgroundCapabilities.allows(name));
    }
    @Test void overlongOrDynamicHoldsRejectedAtAdmission() {
        assertThrows(IllegalArgumentException.class,()->BackgroundCapabilities.validate("key.tap",JsonParser.parseString("{\"ticks\":41}").getAsJsonObject()));
        assertThrows(IllegalArgumentException.class,()->BackgroundCapabilities.validate("key.tap",JsonParser.parseString("{\"ticks\":\"${duration}\"}").getAsJsonObject()));
    }
}
