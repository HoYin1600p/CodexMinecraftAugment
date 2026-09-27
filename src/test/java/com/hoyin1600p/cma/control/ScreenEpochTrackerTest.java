package com.hoyin1600p.cma.control;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ScreenEpochTrackerTest {
    @Test void unchangedScreenKeepsEpoch() {
        var tracker=new ScreenEpochTracker(); Object screen=new Object();
        long first=tracker.observe(screen,null,320,240);
        assertEquals(first,tracker.observe(screen,null,320,240));
        assertDoesNotThrow(()->ScreenEpochTracker.requireCurrent(first,tracker.epoch()));
    }
    @Test void transitionSincePreviousTickMakesEpochStale() {
        var tracker=new ScreenEpochTracker();
        long observed=tracker.observe(new Object(),null,320,240);
        long fresh=tracker.observe(new Object(),null,320,240); // screen replaced before the action starts
        assertNotEquals(observed,fresh);
        assertThrows(IllegalStateException.class,()->ScreenEpochTracker.requireCurrent(observed,fresh));
    }
    @Test void overlayAndResizeAdvanceEpoch() {
        var tracker=new ScreenEpochTracker(); Object screen=new Object();
        long a=tracker.observe(screen,null,320,240);
        long b=tracker.observe(screen,new Object(),320,240);
        long c=tracker.observe(screen,null,320,240);
        long d=tracker.observe(screen,null,640,480);
        assertTrue(a<b && b<c && c<d);
    }
}
