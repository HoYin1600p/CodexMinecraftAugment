package com.hoyin1600p.cma.edition.screens;

import com.hoyin1600p.cma.api.ActionOutcome;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class ConfigScreenTransitionTest {
    private static final class Backend implements ConfigScreenTransition.Backend<Object> {
        final Object parent = new Object(), config = new Object();
        Object current = parent;
        boolean loaded = true, available = true, safe = true;
        int creations, displays;
        Function<Object, Object> creator = screen -> config;
        @Override public Object current() { return current; }
        @Override public String name(Object screen) { return screen == parent ? "parent" : screen == config ? "config" : "other"; }
        @Override public boolean modLoaded(String id) { return loaded; }
        @Override public Optional<Function<Object, Object>> factory(String id) {
            return available ? Optional.of(screen -> { creations++; return creator.apply(screen); }) : Optional.empty();
        }
        @Override public boolean safeParent(Object screen) { return safe && screen == parent; }
        @Override public String unavailableMessage(String id) { return "No registered factory: " + id; }
        @Override public void display(Object screen) { displays++; current = screen; }
    }

    private static void reason(String expected, ActionOutcome outcome) {
        assertFalse(outcome.success());
        assertEquals(false, outcome.data().get("verified"));
        assertEquals(expected, outcome.data().get("reason"));
        assertEquals("example", outcome.data().get("modId"));
    }

    @Test void verifiesOnTheFollowingTickAndRetainsForgeResultFields() {
        Backend backend = new Backend();
        backend.creator = parent -> { assertSame(backend.parent, parent); return backend.config; };
        var transition = new ConfigScreenTransition<>(backend, "example");
        assertNull(transition.tick());
        assertSame(backend.config, backend.current);
        assertEquals(1, backend.creations);
        ActionOutcome result = transition.tick();
        assertTrue(result.success());
        assertEquals(true, result.data().get("verified"));
        assertEquals(false, result.data().get("alreadyOpen"));
        assertEquals("config", result.data().get("screenClass"));
        assertEquals("parent", result.data().get("previousScreen"));
        assertEquals("example", result.data().get("modId"));
        assertEquals(2, result.data().get("elapsedTicks"));
        assertEquals(1, backend.displays);
    }

    @Test void refusesMissingModsUnavailableFactoriesAndUnsafeParentsWithoutDisplaying() {
        Backend missing = new Backend(); missing.loaded = false;
        reason("mod_not_loaded", new ConfigScreenTransition<>(missing, "example").tick());
        Backend absent = new Backend(); absent.available = false;
        reason("config_unavailable", new ConfigScreenTransition<>(absent, "example").tick());
        Backend unsafe = new Backend(); unsafe.safe = false;
        reason("unsafe_parent", new ConfigScreenTransition<>(unsafe, "example").tick());
        for (Backend backend : List.of(missing, absent, unsafe)) {
            assertEquals(0, backend.creations);
            assertEquals(0, backend.displays);
            assertSame(backend.parent, backend.current);
        }
    }

    @Test void rejectsNullAndParentFactoryResults() {
        for (boolean returnsNull : List.of(true, false)) {
            Backend backend = new Backend();
            backend.creator = parent -> returnsNull ? null : parent;
            reason("invalid_factory_result", new ConfigScreenTransition<>(backend, "example").tick());
            assertEquals(0, backend.displays);
            assertSame(backend.parent, backend.current);
        }
    }

    @Test void cancellationRestoresOnlyTheScreenThisTransitionOwns() {
        Backend backend = new Backend();
        var transition = new ConfigScreenTransition<>(backend, "example");
        transition.cancel();
        assertEquals(0, backend.displays);
        assertNull(transition.tick());
        transition.cancel();
        assertSame(backend.parent, backend.current);
        assertEquals(2, backend.displays);

        Backend replaced = new Backend();
        var other = new ConfigScreenTransition<>(replaced, "example");
        assertNull(other.tick());
        Object replacement = new Object(); replaced.current = replacement;
        reason("screen_replaced", other.tick());
        other.cancel();
        assertSame(replacement, replaced.current);
        assertEquals(1, replaced.displays);
    }

    @Test void rejectsInvalidModIds() {
        for (String id : List.of("", "a", "Uppercase", "bad-id", "../path", "a".repeat(65))) {
            assertThrows(IllegalArgumentException.class, () -> new ConfigScreenTransition<>(new Backend(), id));
        }
        assertThrows(IllegalArgumentException.class, () -> ConfigScreenTransition.requireModId(null));
        assertDoesNotThrow(() -> ConfigScreenTransition.requireModId("a".repeat(64)));
    }
}
