package com.hoyin1600p.cma.edition.benchmark;

import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.actions.ActionSchema;
import com.hoyin1600p.cma.edition.actions.ArgumentSchema;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkSchemaParityTest {
    @Test
    void allFiveBenchmarkActionsAreRegisteredWithExpectedFlagsAndArguments() {
        ActionCatalog catalog = ActionCatalog.standard();

        ActionSchema status = catalog.schema("benchmark.status");
        assertNotNull(status);
        assertEquals("benchmark", status.category());
        assertTrue(status.readOnly());
        assertTrue(status.arguments().isEmpty());

        ActionSchema abort = catalog.schema("benchmark.abort");
        assertNotNull(abort);
        assertEquals("benchmark", abort.category());
        assertFalse(abort.readOnly());
        assertTrue(abort.arguments().isEmpty());

        ActionSchema configure = catalog.schema("benchmark.configure");
        assertNotNull(configure);
        assertEquals("benchmark", configure.category());
        assertFalse(configure.readOnly());
        Map<String, ArgumentSchema> configureArgs = byName(configure);
        assertEquals(List.of(
                "speed", "preloadRuns", "warmupTicks", "maxTrialTicks", "compareCycles",
                "frameCsv", "forceSpectator", "reportScreenshots", "speedLadder", "renderDistanceLadder",
                "factoryState", "worldSnapshotId", "hitchThresholdMs", "maxHitches",
                "baselineFile", "independentVariables"
        ), List.copyOf(configureArgs.keySet()));
        configureArgs.values().forEach(arg -> assertFalse(arg.required(), () -> arg.name() + " should be optional"));
        assertEquals(0.1D, configureArgs.get("speed").minimum());
        assertEquals(256.0D, configureArgs.get("speed").maximum());
        assertEquals(List.of("unspecified", "stopped", "kinetic", "belts", "fluids", "contraptions", "trains", "mixed"),
                configureArgs.get("factoryState").enumValues());

        ActionSchema preflight = catalog.schema("benchmark.preflight");
        assertNotNull(preflight);
        assertEquals("benchmark", preflight.category());
        assertTrue(preflight.readOnly());
        Map<String, ArgumentSchema> preflightArgs = byName(preflight);
        assertEquals(14, preflightArgs.size());
        preflightArgs.values().forEach(arg -> assertFalse(arg.required(), () -> arg.name() + " should be optional"));
        assertEquals("minecraft:overworld", preflightArgs.get("expectedDimension").defaultValue());
        assertEquals(32, preflightArgs.get("expectedRenderDistance").defaultValue());
        assertEquals(6000, preflightArgs.get("expectedTimeOfDay").defaultValue());
        assertEquals(260, preflightArgs.get("minimumFrameLimit").defaultValue());

        ActionSchema run = catalog.schema("benchmark.run");
        assertNotNull(run);
        assertEquals("benchmark", run.category());
        assertFalse(run.readOnly());
        Map<String, ArgumentSchema> runArgs = byName(run);
        assertEquals(20, runArgs.size());
        assertTrue(runArgs.get("mode").required());
        assertTrue(runArgs.get("profile").required());
        assertFalse(runArgs.get("count").required());
        assertFalse(runArgs.get("routeFile").required());
        assertFalse(runArgs.get("timeoutTicks").required());
        assertFalse(runArgs.get("disableAfter").required());
        assertEquals(List.of(
                "flight", "compare", "compare-exact", "diagnose", "route",
                "render-sweep", "warm-streaming", "cold-generation", "boundary-churn",
                "create-simulation", "mixed-worst-case"
        ), runArgs.get("mode").enumValues());
        assertEquals(1, runArgs.get("count").defaultValue());
        assertEquals(144000, runArgs.get("timeoutTicks").defaultValue());
        assertEquals(true, runArgs.get("disableAfter").defaultValue());
    }

    private static Map<String, ArgumentSchema> byName(ActionSchema schema) {
        Map<String, ArgumentSchema> map = new LinkedHashMap<>();
        for (ArgumentSchema arg : schema.arguments()) {
            map.put(arg.name(), arg);
        }
        return map;
    }
}
