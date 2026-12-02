package com.hoyin1600p.cma.actor;

import com.hoyin1600p.cma.scenario.ActionCatalog;
import com.hoyin1600p.cma.transport.BridgeActionSchemas;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActorActionsTest {
    private static final double EPSILON = 1e-5;

    @Test
    void namesFollowVanillaRulesAndMapToOfflineUuids() {
        assertEquals("Masu_Actor1", ActorArguments.name("Masu_Actor1"));
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.name("ab"));
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.name("seventeen_letters"));
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.name("bad name"));
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.name(null));
        assertEquals(UUID.nameUUIDFromBytes("OfflinePlayer:Steve".getBytes(StandardCharsets.UTF_8)),
                ActorArguments.offlineUuid("Steve"));
    }

    @Test
    void parsesWaypointPaths() {
        List<ActorArguments.Point> path = ActorArguments.path("1 64 2; 3.5,65,-4 ;");
        assertEquals(List.of(new ActorArguments.Point(1, 64, 2), new ActorArguments.Point(3.5, 65, -4)), path);
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.path(""));
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.path("1 2"));
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.path("1 2 x"));
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.path("1 2 NaN"));
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.path("1 2 40000000"));
        String tooLong = "0 0 0;".repeat(ActorArguments.MAX_WAYPOINTS + 1);
        assertThrows(IllegalArgumentException.class, () -> ActorArguments.path(tooLong));
    }

    @Test
    void steeringMatchesMinecraftYawConvention() {
        assertEquals(0.0F, ActorSteering.yawTowards(0, 1), EPSILON);
        assertEquals(90.0F, ActorSteering.wrapDegrees(ActorSteering.yawTowards(-1, 0)), EPSILON);
        assertEquals(-90.0F, ActorSteering.yawTowards(1, 0), EPSILON);
        assertEquals(-45.0F, ActorSteering.pitchTowards(1, 1, 0), EPSILON);
        assertEquals(10.0F, ActorSteering.approach(0, 90, 10), EPSILON);
        assertEquals(-10.0F, ActorSteering.approach(0, 270, 10), EPSILON);
        assertEquals(185.0F, ActorSteering.approach(170, -175, 30), EPSILON);
    }

    @Test
    void inputMovesAlongTheRequestedWorldDirection() {
        for (float yaw : new float[]{0, 37, 90, -135, 200}) {
            for (double angle = 0; angle < 2 * Math.PI; angle += Math.PI / 5) {
                double directionX = Math.cos(angle);
                double directionZ = Math.sin(angle);
                ActorSteering.Input input = ActorSteering.inputFor(yaw, directionX, directionZ);
                double radians = Math.toRadians(yaw);
                double worldX = input.strafe() * Math.cos(radians) - input.forward() * Math.sin(radians);
                double worldZ = input.forward() * Math.cos(radians) + input.strafe() * Math.sin(radians);
                assertEquals(directionX, worldX, EPSILON);
                assertEquals(directionZ, worldZ, EPSILON);
            }
        }
        ActorSteering.Input ahead = ActorSteering.inputFor(0, 0, 1);
        assertEquals(1.0F, ahead.forward(), EPSILON);
        assertEquals(0.0F, ahead.strafe(), EPSILON);
    }

    @Test
    void validatesArgumentsBeforeQueueing() {
        assertThrows(IllegalArgumentException.class, () -> ActorActions.spawn("ab", null, null, null, null, null, "survival"));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.spawn("Actor", 1.0, null, 2.0, null, null, "survival"));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.spawn("Actor", null, null, null, null, null, "hardcore"));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.spawn("Actor", null, null, null, 400.0, null, "survival"));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.spawn("Actor", null, null, null, null, 91.0, "survival"));
        assertThrows(IllegalArgumentException.class,
                () -> ActorActions.look("Actor", Double.NaN, null, null, null, null, null, false, 15));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.remove(null, false));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.remove("Actor", true));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.move("Actor", "1 2 3", "run", false, 10));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.move("Actor", "1 2 3", "walk", true, 0));
        assertThrows(IllegalArgumentException.class,
                () -> ActorActions.look("Actor", 10.0, null, 1.0, 2.0, 3.0, null, false, 15));
        assertThrows(IllegalArgumentException.class,
                () -> ActorActions.look("Actor", null, 10.0, null, null, null, null, false, 15));
        assertThrows(IllegalArgumentException.class,
                () -> ActorActions.look("Actor", null, null, null, null, null, null, true, 0));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.equip("Actor", "belt", "minecraft:stone", 1));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.equip("Actor", "head", "", 1));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.use("Actor", "main", 1, null, 3, "up"));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.use("Actor", "main", null, null, null, "sideways"));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.attack("Actor", null));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.pose("Actor", null, null, false));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.pose("Actor", null, UUID.randomUUID(), true));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.chat("Actor", " "));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.chat("Actor", "x".repeat(257)));
        assertThrows(IllegalArgumentException.class, () -> ActorActions.chat("Actor", "line\nbreak"));
    }

    @Test
    void classifiesActorListAsReadOnlyAndTheRestAsMutations() {
        BridgeActionSchemas schemas = new BridgeActionSchemas(new ActionCatalog());
        List<String> writes = List.of("actor.spawn", "actor.remove", "actor.move", "actor.stop", "actor.look",
                "actor.equip", "actor.swing", "actor.use", "actor.attack", "actor.pose", "actor.chat");
        assertTrue(schemas.readOnlyActions().contains("actor.list"));
        for (String name : writes) {
            assertFalse(schemas.readOnlyActions().contains(name), name);
            assertEquals("actor", schemas.get(name).category(), name);
            assertEquals("none", schemas.get(name).focusRequirement(), name);
        }
        long actorActions = schemas.all().stream().filter(schema -> schema.name().startsWith("actor.")).count();
        assertEquals(writes.size() + 1, actorActions);
    }
}
