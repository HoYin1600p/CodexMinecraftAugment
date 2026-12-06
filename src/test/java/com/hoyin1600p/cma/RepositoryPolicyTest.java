package com.hoyin1600p.cma;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.transport.LoopbackHttpTransport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    private static final List<String> REQUIRED_CLI_AND_PROTOCOL_FILES = List.of(
            "scripts/history/Test-CmaPrivatePaths.ps1",
            "cma_cli/cli.py",
            "cma_cli/guides.py",
            "cma_cli/mcp_server.py",
            "cma_cli/session.py",
            "install-cli.ps1",
            "pyproject.toml",
            "protocol/manifest.json",
            "third_party/codex-client-control/AUDIT.md"
    );

    private static final List<String> REQUIRED_AGENTS_MD_PHRASES = List.of(
            "cma",
            "Vault Hunters work is not automatically CMA work",
            "mc-check",
            "-slim",
            "127.0.0.1",
            "history/CHANGE_FINGERPRINTS.md",
            "cma guide",
            "client.quit",
            "cma session"
    );

    private static final List<String> REQUIRED_GUIDE_TOPICS = List.of(
            "commands",
            "mcp",
            "testing",
            "benchmarks",
            "gui-epochs",
            "pitfalls",
            "updates",
            "companion",
            "safety",
            "editions",
            "replay",
            "vault",
            "claude",
            "architecture"
    );

    @Test
    void cliAndProtocolVersionStayAlignedWithBuild() throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(Path.of("gradle.properties"))) {
            properties.load(reader);
        }
        String version = properties.getProperty("mod_version");
        int protocolVersion = LoopbackHttpTransport.PROTOCOL_VERSION;

        String cliInit = Files.readString(Path.of("cma_cli/__init__.py"));
        assertTrue(cliInit.contains("__version__ = \"" + version + "\""),
                () -> "cma_cli/__init__.py __version__ must match gradle.properties mod_version " + version);
        assertTrue(cliInit.contains("PROTOCOL_VERSION = " + protocolVersion),
                () -> "cma_cli/__init__.py PROTOCOL_VERSION must match LoopbackHttpTransport.PROTOCOL_VERSION " + protocolVersion);

        JsonObject protocolManifest = JsonParser.parseString(Files.readString(Path.of("protocol/manifest.json")))
                .getAsJsonObject();
        assertEquals(protocolVersion, protocolManifest.get("protocolVersion").getAsInt(),
                "protocol/manifest.json protocolVersion must match LoopbackHttpTransport.PROTOCOL_VERSION");
        assertEquals("endpoints.json", protocolManifest.get("endpointsFile").getAsString());
        String rootSchemaFile = protocolManifest.getAsJsonObject("editions")
                .getAsJsonObject("root-1.18.2")
                .get("file")
                .getAsString();
        assertEquals("actions-root-1.18.2.json", rootSchemaFile);
        assertTrue(Files.isRegularFile(Path.of("protocol").resolve(rootSchemaFile)),
                () -> "Missing root protocol action schema file: protocol/" + rootSchemaFile);

        JsonObject updatesManifest = JsonParser.parseString(Files.readString(Path.of("updates/manifest.json")))
                .getAsJsonObject();
        JsonObject modBlock = updatesManifest.getAsJsonObject("mod");
        assertEquals(version, modBlock.get("version").getAsString(),
                "updates/manifest.json mod.version must match gradle.properties mod_version");
        assertEquals("libs/CodexMinecraftAugment-" + version + ".jar", modBlock.get("jarPath").getAsString(),
                "updates/manifest.json mod.jarPath must match gradle.properties mod_version");
        assertEquals(version, updatesManifest.getAsJsonObject("compatibility").get("recommendedModVersion").getAsString(),
                "updates/manifest.json compatibility.recommendedModVersion must match gradle.properties mod_version");
    }

    @Test
    void repositoryRetainsMandatoryAgentEvidenceWorkflow() throws IOException {
        for (String script : REQUIRED_AGENT_SCRIPTS) {
            assertTrue(Files.isRegularFile(Path.of(script)), () -> "Missing agent evidence script: " + script);
        }
        for (String file : REQUIRED_SKILL_FILES) {
            assertTrue(Files.isRegularFile(Path.of(file)), () -> "Missing CMA skill/package file: " + file);
        }
        for (String file : REQUIRED_CLI_AND_PROTOCOL_FILES) {
            assertTrue(Files.isRegularFile(Path.of(file)), () -> "Missing required CLI/protocol/audit file: " + file);
        }

        assertTrue(Files.readString(Path.of("history/CHANGE_FINGERPRINTS.md"))
                        .contains("## Change Fingerprints"),
                "history/CHANGE_FINGERPRINTS.md must retain the '## Change Fingerprints' heading");

        String instructionsLower = Files.readString(Path.of("AGENTS.md")).toLowerCase(Locale.ROOT);
        for (String phrase : REQUIRED_AGENTS_MD_PHRASES) {
            assertTrue(instructionsLower.contains(phrase.toLowerCase(Locale.ROOT)),
                    () -> "AGENTS.md must retain always-on phrase: " + phrase);
        }

        String guides = Files.readString(Path.of("cma_cli/guides.py"));
        String session = Files.readString(Path.of("cma_cli/session.py"));
        assertTrue(guides.contains("agent-archives"), "cma_cli/guides.py must retain agent-archives layout");
        assertTrue(guides.contains("shadow-runtime-root.txt"), "cma_cli/guides.py must retain shadow-runtime-root.txt");
        assertTrue(guides.contains("audit.jsonl") || session.contains("audit.jsonl"),
                "cma_cli/guides.py or cma_cli/session.py must retain audit.jsonl");
        for (String topic : REQUIRED_GUIDE_TOPICS) {
            assertTrue(guides.contains("\"" + topic + "\""),
                    () -> "cma_cli/guides.py must define built-in guide topic: " + topic);
        }
    }

    @Test
    void bootstrapEntryDocsStaySlimAndLeaveNoLegacyDocs() throws IOException {
        Path agentsPath = Path.of("AGENTS.md");
        Path claudePath = Path.of("CLAUDE.md");
        Path codexSkillPath = Path.of(".agents/skills/cma-work/SKILL.md");
        Path claudeSkillPath = Path.of(".claude/skills/cma-work/SKILL.md");
        Path readmePath = Path.of("README.md");

        long agentsBytes = Files.size(agentsPath);
        long claudeBytes = Files.size(claudePath);
        long codexSkillBytes = Files.size(codexSkillPath);
        long claudeSkillBytes = Files.size(claudeSkillPath);
        long readmeBytes = Files.size(readmePath);

        long codexCombinedBytes = agentsBytes + codexSkillBytes;
        long claudeCombinedBytes = agentsBytes + claudeBytes + claudeSkillBytes;

        assertTrue(codexCombinedBytes <= 4_000L,
                () -> "Codex bootstrap (AGENTS.md + .agents/skills/cma-work/SKILL.md) exceeded 4,000 byte ceiling: "
                        + codexCombinedBytes + " bytes");
        assertTrue(claudeCombinedBytes <= 4_000L,
                () -> "Claude bootstrap (AGENTS.md + CLAUDE.md + .claude/skills/cma-work/SKILL.md) exceeded 4,000 byte ceiling: "
                        + claudeCombinedBytes + " bytes");
        assertTrue(readmeBytes <= 5_000L,
                () -> "README.md exceeded 5,000 byte ceiling: " + readmeBytes + " bytes");

        String readme = Files.readString(readmePath);
        assertTrue(readme.contains("AGENTS.md"), "README.md must link AGENTS.md");
        assertTrue(readme.contains("third_party/codex-client-control/AUDIT.md"),
                "README.md must link third_party/codex-client-control/AUDIT.md");

        String claude = Files.readString(claudePath);
        assertTrue(claude.contains("@AGENTS.md"), "CLAUDE.md must import @AGENTS.md");

        assertFalse(Files.exists(Path.of("CMA_AGENT_HANDBOOK.md")),
                "Legacy CMA_AGENT_HANDBOOK.md must not exist");
        assertFalse(Files.exists(Path.of("docs")),
                "Legacy docs/ directory must not exist");
    }

    @Test
    void localCommandGuideCoversRegisteredInGameCommands() throws IOException {
        String guides = Files.readString(Path.of("cma_cli/guides.py"));
        int start = guides.indexOf("\"commands\": GuideCard(");
        int end = guides.indexOf("\"testing\": GuideCard(", start);
        assertTrue(start >= 0 && end > start, "Expected built-in 'commands' guide before 'testing' in cma_cli/guides.py");
        String commandsGuide = guides.substring(start, end);

        String cmaCommandsSrc = Files.readString(Path.of("src/main/java/com/hoyin1600p/cma/client/CmaCommands.java"));
        String worldCommandsSrc = Files.readString(Path.of("src/main/java/com/hoyin1600p/cma/client/WorldCommands.java"));

        for (String topLevel : List.of(
                "status", "result", "cancel", "reset", "message", "chat", "command", "look",
                "tp", "move", "key", "mouse", "ui", "observe", "baritone", "benchmark",
                "diagnostics", "shader", "dh", "input", "client", "bridge", "scenario",
                "world", "wait", "screenshot", "profile", "debug")) {
            assertTrue(cmaCommandsSrc.contains("\"" + topLevel + "\"") || worldCommandsSrc.contains("\"" + topLevel + "\""),
                    () -> "Expected registered command literal in Java source: " + topLevel);
            assertTrue(commandsGuide.contains("/cma " + topLevel),
                    () -> "cma_cli/guides.py 'commands' guide missing /cma " + topLevel);
        }

        for (String requiredSyntax : List.of(
                "/cma key press <translationKey>", "/cma key release <translationKey>",
                "/cma key tap <translationKey> [ticks]", "/cma key releaseAll",
                "/cma benchmark status", "/cma benchmark abort",
                "/cma benchmark diagnose <profile>", "/cma benchmark route <profile> <file>",
                "/cma diagnostics <snapshot", "/cma bridge <status|start|stop|arm|disarm|token rotate>",
                "/cma world checkpoint", "/cma world inspect", "/cma world use", "/cma world attack")) {
            assertTrue(commandsGuide.contains(requiredSyntax),
                    () -> "cma_cli/guides.py 'commands' guide missing syntax: " + requiredSyntax);
        }
        assertFalse(commandsGuide.contains("/cma benchmark <status|abort|"),
                "cma_cli/guides.py must not lump argless benchmark status/abort with profile-taking modes");
        assertFalse(commandsGuide.contains("[count|file]"),
                "cma_cli/guides.py must mark <file> as required for /cma benchmark route");

        String benchmarkModesLine = java.util.Arrays.stream(commandsGuide.split("\\R"))
                .filter(line -> line.contains("/cma benchmark <") && line.contains("<profile> [count]"))
                .findFirst()
                .orElse("");
        assertFalse(benchmarkModesLine.isBlank(),
                "cma_cli/guides.py must document the shared `/cma benchmark <modes> <profile> [count]` line");
        java.util.Set<String> registeredBenchmarkModes = new java.util.TreeSet<>();
        java.util.regex.Matcher regMatcher = java.util.regex.Pattern
                .compile("benchmarkRunCommand\\(\"([^\"]+)\"")
                .matcher(cmaCommandsSrc);
        while (regMatcher.find()) {
            registeredBenchmarkModes.add(regMatcher.group(1));
        }
        assertFalse(registeredBenchmarkModes.isEmpty(),
                "Expected benchmarkRunCommand(...) registrations in CmaCommands.java");

        java.util.regex.Matcher docMatcher = java.util.regex.Pattern
                .compile("/cma benchmark <([^>]+)> <profile> \\[count\\]")
                .matcher(benchmarkModesLine);
        assertTrue(docMatcher.find(),
                "cma_cli/guides.py benchmark line must match `/cma benchmark <mode1|mode2|...> <profile> [count]`");
        java.util.Set<String> documentedBenchmarkModes = new java.util.TreeSet<>();
        for (String part : docMatcher.group(1).split("\\|")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                documentedBenchmarkModes.add(trimmed);
            }
        }
        assertEquals(registeredBenchmarkModes, documentedBenchmarkModes,
                "cma_cli/guides.py benchmark profile modes must exactly match benchmarkRunCommand(...) modes in CmaCommands.java");
    }
}
