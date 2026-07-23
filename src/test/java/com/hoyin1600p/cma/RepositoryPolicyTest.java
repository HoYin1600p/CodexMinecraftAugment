package com.hoyin1600p.cma;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RepositoryPolicyTest {
    private static final List<String> REQUIRED_AGENT_SCRIPTS = List.of(
            "scripts/agent/Start-CmaAgentSession.ps1",
            "scripts/agent/Invoke-CmaLoggedCommand.ps1",
            "scripts/agent/Write-CmaAgentEvent.ps1",
            "scripts/agent/Add-CmaAgentArtifact.ps1",
            "scripts/agent/Get-CmaAgentSession.ps1",
            "scripts/agent/Close-CmaAgentSession.ps1"
    );

    @Test
    void repositoryRetainsMandatoryAgentEvidenceWorkflow() throws IOException {
        String instructions = Files.readString(Path.of("AGENTS.md"));
        String handbook = Files.readString(Path.of("CMA_AGENT_HANDBOOK.md"));

        for (String script : REQUIRED_AGENT_SCRIPTS) {
            assertTrue(Files.isRegularFile(Path.of(script)), () -> "Missing agent evidence script: " + script);
            assertTrue(instructions.contains(Path.of(script).getFileName().toString()),
                    () -> "AGENTS.md does not reference required script: " + script);
        }
        assertTrue(instructions.contains("Change Fingerprints"));
        assertTrue(handbook.contains("Mandatory agent evidence retention"));
        assertTrue(handbook.contains("agent-archives/YYYY-MM-DD"));
    }
}
