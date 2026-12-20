package com.hoyin1600p.cma.control;

import com.google.gson.JsonObject;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.scenario.ActionCatalog;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SequentialActionTest {
    @Test
    void keyedSequentialStoresStepDataUnderExplicitKeys() throws Exception {
        ControlAction first = stub("screen.connect", Map.of("host", "127.0.0.1"));
        ControlAction second = stub("wait.world", Map.of("loaded", true));
        SequentialAction sequence = SequentialAction.keyed("screen.connect", "Connect and wait", List.of(
                new SequentialAction.Step("screen_connect", first),
                new SequentialAction.Step("wait_world", second)
        ));

        assertEquals("screen.connect", sequence.type());
        ActionExecution execution = sequence.start(null);
        assertEquals(null, execution.tick(null));
        ActionOutcome finalOutcome = execution.tick(null);
        assertTrue(finalOutcome.success());
        assertEquals(Map.of("host", "127.0.0.1"), finalOutcome.data().get("screen_connect"));
        assertEquals(Map.of("loaded", true), finalOutcome.data().get("wait_world"));
    }

    @Test
    void screenConnectWaitForWorldUsesLegacyResultKeysWithCanonicalTypes() {
        JsonObject args = new JsonObject();
        args.addProperty("address", "127.0.0.1:25565");
        args.addProperty("waitForWorld", true);
        ControlAction action = new ActionCatalog().create("screen.connect", args);

        SequentialAction sequential = assertInstanceOf(SequentialAction.class, action);
        assertEquals("screen.connect", sequential.type());
        assertEquals(List.of("screen_connect", "wait_world"),
                sequential.steps().stream().map(SequentialAction.Step::key).toList());
        assertEquals(List.of("screen.connect", "wait.world"),
                sequential.steps().stream().map(step -> step.action().type()).toList());
    }

    private static ControlAction stub(String type, Map<String, Object> data) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return type;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> ActionOutcome.success("ok", data);
            }
        };
    }
}
