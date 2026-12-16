package com.hoyin1600p.cma.edition.baritone;

import com.hoyin1600p.cma.baritone.BaritonePolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BaritonePolicyTest {
    @Test
    void defaultsMatchRootNonDestructiveContract() {
        BaritonePolicy policy = BaritonePolicy.defaults();

        assertTrue(policy.enabled());
        assertFalse(policy.allowBreak());
        assertFalse(policy.allowPlace());
        assertFalse(policy.allowInventory());
        assertFalse(policy.allowWaterBucketFall());
        assertFalse(policy.allowPortals());
        assertFalse(policy.chatCommands());
        assertFalse(policy.renderPath());
        assertFalse(policy.renderGoal());
        assertEquals(12000, policy.navigationTimeoutTicks());

        Map<String, Object> status = policy.asStatusMap();
        assertEquals(List.of(
                "allowBreak",
                "allowPlace",
                "allowInventory",
                "allowWaterBucketFall",
                "allowPortals",
                "chatCommands",
                "renderPath",
                "renderGoal",
                "navigationTimeoutTicks"
        ), List.copyOf(status.keySet()));
        assertEquals(12000, status.get("navigationTimeoutTicks"));
    }

    @Test
    void enforcesTimeoutBounds() {
        assertThrows(IllegalArgumentException.class, () -> new BaritonePolicy(
                true, false, false, false, false, false, false, false, false, 19));
        assertThrows(IllegalArgumentException.class, () -> new BaritonePolicy(
                true, false, false, false, false, false, false, false, false, 144001));

        BaritonePolicy min = new BaritonePolicy(
                true, false, false, false, false, false, false, false, false, 20);
        BaritonePolicy max = new BaritonePolicy(
                true, false, false, false, false, false, false, false, false, 144000);
        assertEquals(20, min.navigationTimeoutTicks());
        assertEquals(144000, max.navigationTimeoutTicks());
    }

    @Test
    void runtimeInfoParsesPropertiesAndGracefulDefaults() {
        BaritoneRuntimeInfo unknown = BaritoneRuntimeInfo.unknown();
        assertEquals("unknown", unknown.kind());
        assertEquals("unknown", unknown.version());
        assertFalse(unknown.isEmbedded());
        assertFalse(unknown.isNotEmbedded());
        assertFalse(unknown.matchesLoadedModVersion("1.8.6"));

        Properties props = new Properties();
        props.setProperty("kind", "source-build");
        props.setProperty("repo", "cabaletta/baritone");
        props.setProperty("buildCommit", "efed17c800000000000000000000000000000000");
        props.setProperty("branch", "1.20.1");
        props.setProperty("version", "1.10.5+cma.src.efed17c");
        props.setProperty("expectedModVersion", "1.10.5");
        props.setProperty("file", "baritone-unoptimized-fabric-1.10.5+cma.src.efed17c.jar");
        props.setProperty("sha256", "ABCD");
        props.setProperty("patches", "exclude-nether-pathfinder, neoforge-mixins-toml");
        props.setProperty("loader", "fabric");
        props.setProperty("minecraft", "1.20.1");

        BaritoneRuntimeInfo info = BaritoneRuntimeInfo.fromProperties(props);
        assertTrue(info.isEmbedded());
        assertFalse(info.isNotEmbedded());
        assertEquals("baritone", info.modId());
        assertEquals("efed17c800000000000000000000000000000000", info.commit());
        assertEquals(List.of("exclude-nether-pathfinder", "neoforge-mixins-toml"), info.patches());
        assertTrue(info.matchesLoadedModVersion("1.10.5"));
        assertFalse(info.matchesLoadedModVersion("1.10.4"));
        assertFalse(info.matchesLoadedModVersion(""));
    }
}
