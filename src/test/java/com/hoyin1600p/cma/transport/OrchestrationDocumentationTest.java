package com.hoyin1600p.cma.transport;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrchestrationDocumentationTest {
    @Test
    void repositoryShipsDurablePlanOrchestrationContract() throws IOException {
        Path runnerPath = Path.of("scripts/cma-plan.ps1");
        Path controllerPath = Path.of("scripts/cma-controller.ps1");
        Path acceptancePath = Path.of("scripts/tests/Test-CmaPlan.ps1");
        Path mockPath = Path.of("scripts/tests/cma-plan-mock-server.ps1");
        Path documentationPath = Path.of("docs/ORCHESTRATION.md");
        Path examplePath = Path.of("examples/orchestration/observation-smoke-test.json");
        Path benchmarkExamplePath = Path.of("examples/orchestration/vro-benchmark-matrix.json");

        assertTrue(Files.isRegularFile(runnerPath));
        assertTrue(Files.isRegularFile(controllerPath));
        assertTrue(Files.isRegularFile(acceptancePath));
        assertTrue(Files.isRegularFile(mockPath));
        assertTrue(Files.isRegularFile(documentationPath));
        assertTrue(Files.isRegularFile(examplePath));
        assertTrue(Files.isRegularFile(benchmarkExamplePath));

        String runner = Files.readString(runnerPath);
        String controller = Files.readString(controllerPath);
        String documentation = Files.readString(documentationPath);
        String handbook = Files.readString(Path.of("CMA_AGENT_HANDBOOK.md"));

        assertTrue(runner.contains("WAITING_OPERATOR"));
        assertTrue(runner.contains("allowMutating"));
        assertTrue(runner.contains("operatorResolution"));
        assertTrue(runner.contains("Invoke-PlanRun"));
        assertTrue(controller.contains("Process-PlanInbox"));
        assertTrue(controller.contains("Resume-UnfinishedPlanRuns"));
        assertTrue(documentation.contains("resumePolicy"));
        assertTrue(documentation.contains("retry.allowMutating"));
        assertTrue(documentation.contains("scripts\\tests\\Test-CmaPlan.ps1"));
        assertTrue(handbook.contains("### 6.20 External orchestration"));

        JsonObject example = JsonParser.parseString(Files.readString(examplePath)).getAsJsonObject();
        assertEquals(1, example.get("schemaVersion").getAsInt());
        assertTrue(example.getAsJsonArray("steps").size() > 0);
        assertTrue(example.getAsJsonArray("cleanup").size() > 0);

        JsonObject benchmark = JsonParser.parseString(Files.readString(benchmarkExamplePath)).getAsJsonObject();
        assertTrue(benchmark.getAsJsonArray("steps").toString().contains("benchmark.run"));
        assertTrue(benchmark.getAsJsonArray("cleanup").toString().contains("benchmark.abort"));
    }
}
