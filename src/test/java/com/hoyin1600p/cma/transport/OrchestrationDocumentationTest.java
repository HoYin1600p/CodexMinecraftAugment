package com.hoyin1600p.cma.transport;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrchestrationDocumentationTest {
    @Test
    void repositoryShipsDurablePlanOrchestrationContract() throws IOException {
        Path runnerPath = Path.of("scripts/cma-plan.ps1");
        Path controllerPath = Path.of("scripts/cma-controller.ps1");
        Path acceptancePath = Path.of("scripts/tests/Test-CmaPlan.ps1");
        Path mockPath = Path.of("scripts/tests/cma-plan-mock-server.ps1");
        Path endpointsPath = Path.of("protocol/endpoints.json");
        Path bridgeCliPath = Path.of("cma_cli/bridge.py");
        Path guidesCliPath = Path.of("cma_cli/guides.py");
        Path examplePath = Path.of("examples/orchestration/observation-smoke-test.json");
        Path benchmarkExamplePath = Path.of("examples/orchestration/vro-benchmark-matrix.json");
        Path nativeRunnerPath = Path.of("scripts/cma-native-plan.ps1");
        Path nativeExamplePath = Path.of("examples/orchestration/native-plan-example.json");

        assertTrue(Files.isRegularFile(runnerPath));
        assertTrue(Files.isRegularFile(controllerPath));
        assertTrue(Files.isRegularFile(acceptancePath));
        assertTrue(Files.isRegularFile(mockPath));
        assertTrue(Files.isRegularFile(endpointsPath));
        assertTrue(Files.isRegularFile(bridgeCliPath));
        assertTrue(Files.isRegularFile(guidesCliPath));
        assertTrue(Files.isRegularFile(examplePath));
        assertTrue(Files.isRegularFile(benchmarkExamplePath));
        assertTrue(Files.isRegularFile(nativeRunnerPath));
        assertTrue(Files.isRegularFile(nativeExamplePath));

        String runner = Files.readString(runnerPath);
        String controller = Files.readString(controllerPath);
        String bridgeCli = Files.readString(bridgeCliPath);
        String guidesCli = Files.readString(guidesCliPath);

        assertTrue(runner.contains("WAITING_OPERATOR"));
        assertTrue(runner.contains("allowMutating"));
        assertTrue(runner.contains("operatorResolution"));
        assertTrue(runner.contains("Invoke-PlanRun"));
        assertTrue(controller.contains("Process-PlanInbox"));
        assertTrue(controller.contains("Resume-UnfinishedPlanRuns"));
        assertTrue(Files.readString(nativeRunnerPath).contains("/v1/plans"));

        JsonObject endpointsRoot = JsonParser.parseString(Files.readString(endpointsPath)).getAsJsonObject();
        Set<String> routes = new LinkedHashSet<>();
        for (JsonElement element : endpointsRoot.getAsJsonArray("endpoints")) {
            JsonObject endpoint = element.getAsJsonObject();
            routes.add(endpoint.get("method").getAsString() + " " + endpoint.get("path").getAsString());
        }
        assertTrue(routes.contains("POST /v1/plans"), "protocol/endpoints.json must document POST /v1/plans");
        assertTrue(routes.contains("GET /v1/plans/{planId}"),
                "protocol/endpoints.json must document GET /v1/plans/{planId}");
        assertTrue(routes.contains("GET /v1/plans/{planId}/events"),
                "protocol/endpoints.json must document GET /v1/plans/{planId}/events");
        assertTrue(routes.contains("POST /v1/plans/{planId}/cancel"),
                "protocol/endpoints.json must document POST /v1/plans/{planId}/cancel");

        assertTrue(bridgeCli.contains("/v1/plans"), "cma_cli/bridge.py must implement /v1/plans");
        assertTrue(bridgeCli.contains("NEEDS_ATTENTION"), "cma_cli/bridge.py must handle NEEDS_ATTENTION");
        assertTrue(guidesCli.contains("cma plan"), "cma_cli/guides.py must document cma plan");
        assertTrue(guidesCli.contains("controller-runtime"), "cma_cli/guides.py must document controller-runtime");

        JsonObject example = JsonParser.parseString(Files.readString(examplePath)).getAsJsonObject();
        assertEquals(1, example.get("schemaVersion").getAsInt());
        assertTrue(example.getAsJsonArray("steps").size() > 0);
        assertTrue(example.getAsJsonArray("cleanup").size() > 0);

        JsonObject benchmark = JsonParser.parseString(Files.readString(benchmarkExamplePath)).getAsJsonObject();
        assertTrue(benchmark.getAsJsonArray("steps").toString().contains("benchmark.run"));
        assertTrue(benchmark.getAsJsonArray("cleanup").toString().contains("benchmark.abort"));

        JsonObject nativeExample = JsonParser.parseString(Files.readString(nativeExamplePath)).getAsJsonObject();
        assertTrue(nativeExample.getAsJsonArray("steps").size() > 0);
        assertTrue(nativeExample.getAsJsonArray("cleanup").toString().contains("key.release_all"));
    }
}
