package com.hoyin1600p.cma.transport;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class FastSessionDocumentationTest {
    @Test
    void retainsFastSessionRunnerTestAndDocumentation() throws IOException {
        assertTrue(Files.isRegularFile(Path.of("scripts/cma-fast-session.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/cma-bridge-ready.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/tests/Test-CmaFastSession.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/prism-codex.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/tests/Test-PrismCodex.ps1")));
        assertTrue(Files.isRegularFile(Path.of("docs/PRISM_CONTROL.md")));
        assertTrue(Files.isRegularFile(Path.of("examples/orchestration/fast-sequence-example.json")));

        String handbook = com.hoyin1600p.cma.HandbookTestSupport.readFullHandbook();
        assertTrue(handbook.contains("cma-fast-session.ps1"));
        assertTrue(handbook.contains("inventory.inspect"));
        assertTrue(handbook.contains("inventory.click"));
        assertTrue(handbook.contains("observe.click_current"));
        assertTrue(handbook.contains("screen.enter_world"));
        assertTrue(handbook.contains("cma-bridge-ready.ps1"));
        assertTrue(handbook.contains("prism-codex.ps1"));
    }
}
