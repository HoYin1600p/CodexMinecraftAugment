package com.hoyin1600p.cma.screen;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.scenario.ActionCatalog;
import com.hoyin1600p.cma.transport.BridgeActionSchemas;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MenuActionsTest {
    @Test void opensPauseWithoutKeysAndVerifiesOnFollowingTick() throws Exception {
        Fake menus = new Fake();
        ActionExecution run = MenuActions.action(null, ignored -> menus).start(null);
        assertNull(run.tick(null));
        assertEquals(1, menus.pauseCalls);
        var result = run.tick(null);
        assertTrue(result.success());
        assertEquals(true, result.data().get("verified"));
        assertEquals("pause", result.data().get("screenClass"));
    }

    @Test void refusesToDiscardOtherScreensOrOpenWithoutWorld() throws Exception {
        Fake menus = new Fake(); menus.current = "unsaved-editor";
        assertFalse(MenuActions.action(null, ignored -> menus).start(null).tick(null).success());
        assertEquals("unsaved-editor", menus.current);
        menus.current = null; menus.world = false;
        assertFalse(MenuActions.action(null, ignored -> menus).start(null).tick(null).success());
        assertEquals(0, menus.pauseCalls);
    }

    @Test void alreadyOpenPauseIsIdempotent() throws Exception {
        Fake menus = new Fake(); menus.current = menus.pause;
        var result = MenuActions.action(null, ignored -> menus).start(null).tick(null);
        assertTrue(result.success());
        assertEquals(true, result.data().get("alreadyOpen"));
        assertEquals(0, menus.pauseCalls);
    }

    @Test void verifiesExactConfigInstanceAndRestoresOnlyOwnedScreenOnCancel() throws Exception {
        Fake menus = new Fake(); menus.current = menus.pause;
        ActionExecution run = MenuActions.action("example", ignored -> menus).start(null);
        assertNull(run.tick(null));
        assertSame(menus.config, menus.current);
        assertTrue(run.tick(null).success());
        run.cancel(null);
        assertSame(menus.pause, menus.current);
        run = MenuActions.action("example", ignored -> menus).start(null);
        assertNull(run.tick(null));
        menus.current = "external-screen";
        assertFalse(run.tick(null).success());
        run.cancel(null);
        assertEquals("external-screen", menus.current);
    }

    @Test void missingModAndUnsupportedFactoryAreExplicitAndDoNotChangeScreen() throws Exception {
        Fake menus = new Fake(); menus.current = menus.pause; menus.loaded = false;
        var missing = MenuActions.action("example", ignored -> menus).start(null).tick(null);
        assertEquals("mod_not_loaded", missing.data().get("reason"));
        menus.loaded = true; menus.available = false;
        var unavailable = MenuActions.action("example", ignored -> menus).start(null).tick(null);
        assertEquals("config_unavailable", unavailable.data().get("reason"));
        assertSame(menus.pause, menus.current);
        assertEquals(0, menus.factoryCalls);
    }

    @Test void nullFactoryAndUnsafeParentFailWithoutClaimingSuccess() throws Exception {
        Fake menus = new Fake(); menus.current = "editor";
        assertEquals("unsafe_parent", MenuActions.action("example", ignored -> menus).start(null).tick(null).data().get("reason"));
        assertEquals(0, menus.factoryCalls);
        menus.current = menus.pause; menus.config = null;
        assertEquals("invalid_factory_result", MenuActions.action("example", ignored -> menus).start(null).tick(null).data().get("reason"));
        assertSame(menus.pause, menus.current);
    }

    @Test void catalogValidatesIdsAndExposesMutatingFocusIndependentSchemas() {
        ActionCatalog catalog = new ActionCatalog();
        assertNotNull(catalog.create("screen.open_pause_menu", null));
        assertThrows(IllegalArgumentException.class, () -> catalog.create("screen.open_mod_config", null));
        JsonObject arguments = new JsonObject(); arguments.addProperty("modId", "../arbitrary.Class");
        assertThrows(IllegalArgumentException.class, () -> catalog.create("screen.open_mod_config", arguments));
        arguments.addProperty("modId", "examplemod");
        assertNotNull(catalog.create("screen.open_mod_config", arguments));
        assertNotNull(new BridgeActionSchemas(catalog));
    }

    private static final class Fake implements MenuActions.Backend {
        Object current;
        final Object pause = "pause";
        Object config = "config";
        boolean world = true, loaded = true, available = true;
        int pauseCalls, factoryCalls;
        public Object current() { return current; }
        public String name(Object screen) { return screen == null ? "none" : screen.toString(); }
        public boolean worldLoaded() { return world; }
        public boolean pauseScreen(Object screen) { return screen == pause; }
        public boolean configParent(Object screen) { return screen == pause; }
        public boolean modLoaded(String id) { return loaded; }
        public boolean configAvailable(String id) { return available; }
        public Object createConfig(String id, Object parent) { factoryCalls++; return config; }
        public void pause() { pauseCalls++; current = pause; }
        public void display(Object screen) { current = screen; }
    }
}
