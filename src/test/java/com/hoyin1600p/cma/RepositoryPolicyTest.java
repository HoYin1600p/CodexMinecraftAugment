package com.hoyin1600p.cma;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RepositoryPolicyTest {
    @Test
    void handbookCurrentVersionAndArtifactStayAlignedWithBuild() throws IOException {
        java.util.Properties properties = new java.util.Properties();
        try (var reader = Files.newBufferedReader(Path.of("gradle.properties"))) { properties.load(reader); }
        String version = properties.getProperty("mod_version");
        String handbook = Files.readString(Path.of("CMA_AGENT_HANDBOOK.md"));
        assertTrue(handbook.contains("| Current version | `" + version + "` |"));
        assertTrue(handbook.contains("| Complete artifact | `libs/CodexMinecraftAugment-" + version + ".jar` |"));
    }
    private static final List<String> REQUIRED_AGENT_SCRIPTS = List.of(
            "scripts/agent/Start-CmaAgentSession.ps1",
            "scripts/agent/Invoke-CmaLoggedCommand.ps1",
            "scripts/agent/Write-CmaAgentEvent.ps1",
            "scripts/agent/Add-CmaAgentArtifact.ps1",
            "scripts/agent/Get-CmaAgentSession.ps1",
            "scripts/agent/Close-CmaAgentSession.ps1"
    );

    private static final List<String> REQUIRED_SKILL_FILES = List.of(
            ".agents/skills/cma-work/SKILL.md",
            ".agents/skills/cma-work/agents/openai.yaml",
            ".agents/skills/cma-work/scripts/Start-CmaWork.ps1",
            ".agents/skills/cma-work/scripts/Finish-CmaWork.ps1",
            "scripts/history/Sync-CmaLocalAuditHistory.ps1",
            "scripts/history/Register-CmaInstanceHistory.ps1",
            "updates/manifest.json",
            "updates/feed.jsonl",
            "limitations/windows-control-gaps.jsonl",
            "limitations/known-windows-control.md"
    );

    @Test
    void repositoryRetainsMandatoryAgentEvidenceWorkflow() throws IOException {
        String instructions = Files.readString(Path.of("AGENTS.md"));
        String handbook = Files.readString(Path.of("CMA_AGENT_HANDBOOK.md"));

        for (String script : REQUIRED_AGENT_SCRIPTS) {
            assertTrue(Files.isRegularFile(Path.of(script)), () -> "Missing agent evidence script: " + script);
        }
        for (String file : REQUIRED_SKILL_FILES) {
            assertTrue(Files.isRegularFile(Path.of(file)), () -> "Missing CMA skill/package file: " + file);
        }
        assertTrue(instructions.contains(".agents/skills/cma-work/SKILL.md"));
        assertTrue(instructions.contains("SkipUpdateCheck"));
        assertTrue(instructions.contains("Invoke-CmaLoggedCommand.ps1"));
        assertTrue(Files.readString(Path.of("docs/agent/CHANGE_FINGERPRINTS.md"))
                .contains("## Change Fingerprints"));
        assertTrue(handbook.contains("Mandatory agent evidence retention"));
        assertTrue(handbook.contains("Agent skill, package updates, and capability gaps"));
        assertTrue(handbook.contains("agent-archives/YYYY-MM-DD"));
        assertTrue(Files.isRegularFile(Path.of("scripts/history/Test-CmaPrivatePaths.ps1")));
        assertTrue(handbook.contains("<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>/audit.jsonl"));
    }
}
