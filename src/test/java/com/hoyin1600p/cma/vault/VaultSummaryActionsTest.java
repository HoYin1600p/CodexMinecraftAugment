package com.hoyin1600p.cma.vault;

import com.hoyin1600p.cma.observation.RenderedTextRecorder;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VaultSummaryActionsTest {
    private static final int LINE_HEIGHT = 9;

    private static int width(String text) {
        return text.length() * 5;
    }

    // VH 22.0.1-remastered.7226 VaultEndScreen at GUI scale 4: the Claim label was drawn at 258,277
    @Test
    void clicksTheCentreOfTheDrawnClaimLabel() {
        List<RenderedTextRecorder.Entry> entries = List.of(
                new RenderedTextRecorder.Entry("font", "Defeated", 120, 40, 0xFFFFFF),
                new RenderedTextRecorder.Entry("font", "Claim", 258, 277, 0xFFFFFF));
        assertArrayEquals(new double[]{270.5D, 281.5D},
                VaultSummaryActions.labelCentre(entries, VaultSummaryActionsTest::width, LINE_HEIGHT));
    }

    @Test
    void prefersClaimOverCloseAndIgnoresTooltipLines() {
        List<RenderedTextRecorder.Entry> entries = List.of(
                new RenderedTextRecorder.Entry("tooltip", "Claim", 10, 10, 0),
                new RenderedTextRecorder.Entry("font", "Close", 100, 200, 0),
                new RenderedTextRecorder.Entry("font", "claim", 300, 250, 0));
        double[] point = VaultSummaryActions.labelCentre(entries, VaultSummaryActionsTest::width, LINE_HEIGHT);
        assertArrayEquals(new double[]{312.5D, 254.5D}, point);
    }

    @Test
    void fallsBackToTheCloseLabelOfARunThatPaysNothing() {
        List<RenderedTextRecorder.Entry> entries = List.of(new RenderedTextRecorder.Entry("font", "Close", 100, 200, 0));
        assertArrayEquals(new double[]{112.5D, 204.5D},
                VaultSummaryActions.labelCentre(entries, VaultSummaryActionsTest::width, LINE_HEIGHT));
    }

    @Test
    void noLabelMeansNoClick() {
        List<RenderedTextRecorder.Entry> entries = List.of(new RenderedTextRecorder.Entry("font", "Claim Rewards", 1, 1, 0));
        assertNull(VaultSummaryActions.labelCentre(entries, VaultSummaryActionsTest::width, LINE_HEIGHT));
        assertTrue(VaultSummaryActions.isDone(60, 60));
    }
}
