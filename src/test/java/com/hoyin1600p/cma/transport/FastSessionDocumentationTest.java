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

import static org.junit.jupiter.api.Assertions.assertTrue;

class FastSessionDocumentationTest {
    @Test
    void retainsFastSessionRunnerTestAndDocumentation() throws IOException {
        assertTrue(Files.isRegularFile(Path.of("scripts/cma-fast-session.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/cma-bridge-ready.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/tests/Test-CmaFastSession.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/prism-codex.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/tests/Test-PrismCodex.ps1")));
        assertTrue(Files.isRegularFile(Path.of("examples/orchestration/fast-sequence-example.json")));
        assertTrue(Files.isRegularFile(Path.of("cma_cli/instance.py")));
        assertTrue(Files.isRegularFile(Path.of("protocol/actions-root-1.18.2.json")));

        JsonObject actionSchema = JsonParser.parseString(Files.readString(Path.of("protocol/actions-root-1.18.2.json")))
                .getAsJsonObject();
        Set<String> actions = new LinkedHashSet<>();
        for (JsonElement element : actionSchema.getAsJsonArray("actions")) {
            actions.add(element.getAsString());
        }
        assertTrue(actions.contains("inventory.inspect"), "protocol/actions-root-1.18.2.json must document inventory.inspect");
        assertTrue(actions.contains("inventory.click"), "protocol/actions-root-1.18.2.json must document inventory.click");
        assertTrue(actions.contains("observe.click_current"),
                "protocol/actions-root-1.18.2.json must document observe.click_current");
        assertTrue(actions.contains("screen.enter_world"),
                "protocol/actions-root-1.18.2.json must document screen.enter_world");

        String instanceCli = Files.readString(Path.of("cma_cli/instance.py"));
        assertTrue(instanceCli.contains("command=\"instance ready\""), "cma_cli/instance.py must implement 'ready'");
        assertTrue(instanceCli.contains("command=\"instance new-world\""), "cma_cli/instance.py must implement 'new-world'");
        assertTrue(instanceCli.contains("command=\"instance quit\""), "cma_cli/instance.py must implement 'quit'");
    }
}
