package com.hoyin1600p.cma.edition.baritone;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.actions.HarvestGeometry;
import com.hoyin1600p.cma.edition.actions.TreeHarvestAction;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeHarvestLogicTest {
    @Test
    void detectsToolIdentityChangeAndEmptyHand() {
        Object ironAxe = new Object();
        Object stoneAxe = new Object();

        assertTrue(TreeHarvestAction.isRequiredToolHeld(ironAxe, ironAxe, false));
        assertFalse(TreeHarvestAction.isRequiredToolHeld(ironAxe, ironAxe, true),
                "Empty hand must fail even if item reference matches");
        assertFalse(TreeHarvestAction.isRequiredToolHeld(ironAxe, stoneAxe, false),
                "Swapping to a different tool item identity must fail");
        assertFalse(TreeHarvestAction.isRequiredToolHeld(null, ironAxe, false));
    }

    @Test
    void countsLogsOnlyInFirst36MainInventorySlots() {
        // Container has 41 slots (36 main + 4 armor + 1 offhand); slots 36..40 MUST be ignored.
        int[] counts = new int[41];
        counts[0] = 4;
        counts[17] = 12;
        counts[35] = 3;
        counts[36] = 64; // armor slot — ignored
        counts[40] = 64; // offhand slot — ignored

        int counted = HarvestGeometry.countMainSlots(
                counts.length,
                slot -> counts[slot] > 0,
                slot -> counts[slot]
        );
        assertEquals(19, counted);
        assertEquals(36, HarvestGeometry.MAIN_INVENTORY_SLOTS);

        // Smaller container size does not overflow.
        assertEquals(4, HarvestGeometry.countMainSlots(1, slot -> slot == 0, slot -> 4));
    }

    @Test
    void retriesMiningOnlyOnNoVisibleFacePrefixUpToMaxRetries() {
        String retryable = "No visible face of 10, 65, -4 was reachable within 100 ticks";
        assertTrue(TreeHarvestAction.shouldRetryMiningFailure(retryable, 0));
        assertTrue(TreeHarvestAction.shouldRetryMiningFailure(retryable, 1));
        assertTrue(TreeHarvestAction.shouldRetryMiningFailure(retryable, 2));
        assertFalse(TreeHarvestAction.shouldRetryMiningFailure(retryable, 3));

        assertFalse(TreeHarvestAction.shouldRetryMiningFailure(
                "Block at 10, 65, -4 did not change within 300 ticks", 0));
        assertFalse(TreeHarvestAction.shouldRetryMiningFailure(
                "Crosshair could not acquire block", 0));
        assertFalse(TreeHarvestAction.shouldRetryMiningFailure(null, 0));
    }

    @Test
    void forwardsCancelToDelegatedMiningRunAndAlwaysRunsCleanup() {
        AtomicBoolean miningCancelled = new AtomicBoolean(false);
        AtomicBoolean baritoneStopped = new AtomicBoolean(false);

        ActionRun delegatedMining = new ActionRun() {
            @Override
            public ActionOutcome tick(ActionContext context) {
                return null;
            }

            @Override
            public void cancel(ActionContext context) {
                miningCancelled.set(true);
            }
        };

        TreeHarvestAction.cancelActiveMining(delegatedMining, null, () -> baritoneStopped.set(true));
        assertTrue(miningCancelled.get(), "Cancel must be forwarded to delegated mining run");
        assertTrue(baritoneStopped.get(), "Cleanup must stop Baritone after cancelling mining");

        // Even if delegated mining cancel throws, Baritone cleanup still executes.
        AtomicBoolean cleanupRanOnThrow = new AtomicBoolean(false);
        ActionRun throwingMining = new ActionRun() {
            @Override
            public ActionOutcome tick(ActionContext context) {
                return null;
            }

            @Override
            public void cancel(ActionContext context) {
                throw new IllegalStateException("mining cancel failed");
            }
        };
        assertThrows(IllegalStateException.class, () ->
                TreeHarvestAction.cancelActiveMining(throwingMining, null, () -> cleanupRanOnThrow.set(true)));
        assertTrue(cleanupRanOnThrow.get());
    }

    @Test
    void validatesHarvestArguments() {
        TreeHarvestAction.validateArguments(16, 64, 1);
        TreeHarvestAction.validateArguments(1, 1, 0);
        TreeHarvestAction.validateArguments(128, 256, 256);

        assertThrows(IllegalArgumentException.class, () -> TreeHarvestAction.validateArguments(0, 64, 1));
        assertThrows(IllegalArgumentException.class, () -> TreeHarvestAction.validateArguments(129, 64, 1));
        assertThrows(IllegalArgumentException.class, () -> TreeHarvestAction.validateArguments(16, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> TreeHarvestAction.validateArguments(16, 64, 65));
        assertThrows(IllegalArgumentException.class, () -> TreeHarvestAction.validateArguments(16, 64, -1));
    }
}
