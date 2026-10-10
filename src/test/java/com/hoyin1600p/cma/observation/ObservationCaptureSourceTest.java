package com.hoyin1600p.cma.observation;

import com.hoyin1600p.cma.scenario.ActionCatalog;
import com.hoyin1600p.cma.transport.BridgeActionSchemas;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ObservationCaptureSourceTest {
    @Test
    void parsesWorldByDefaultAndWindowExplicitly() {
        assertEquals(ObservationService.CaptureSource.WORLD, ObservationService.CaptureSource.parse(null));
        assertEquals(ObservationService.CaptureSource.WORLD, ObservationService.CaptureSource.parse(""));
        assertEquals(ObservationService.CaptureSource.WORLD, ObservationService.CaptureSource.parse("world"));
        assertEquals(ObservationService.CaptureSource.WINDOW, ObservationService.CaptureSource.parse("window"));
    }

    @Test
    void rejectsUnknownSources() {
        assertThrows(IllegalArgumentException.class, () -> ObservationService.CaptureSource.parse("WINDOW"));
        assertThrows(IllegalArgumentException.class, () -> ObservationService.CaptureSource.parse("desktop"));
    }

    @Test
    void schemaExposesTheSourceEnumWithWorldDefault() {
        BridgeActionSchemas.ArgumentSchema source = new BridgeActionSchemas(new ActionCatalog()).get("observe.capture").arguments()
                .stream().filter(argument -> argument.name().equals("source")).findFirst().orElseThrow();
        assertEquals(List.of("world", "window"), source.enumValues());
        assertEquals("world", source.defaultValue());
        assertEquals(false, source.required());
    }
}
