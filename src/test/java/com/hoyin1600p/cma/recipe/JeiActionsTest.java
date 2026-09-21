package com.hoyin1600p.cma.recipe;

import com.hoyin1600p.cma.scenario.ActionCatalog;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JeiActionsTest {
    @Test void operatesWithoutJeiOnTheRuntimeClasspath() throws Exception {
        var status = new ActionCatalog().create("jei.status", null).start(null).tick(null);
        assertTrue(status.success());
        assertEquals(false, status.data().get("available"));
        assertFalse(new ActionCatalog().create("jei.categories", null).start(null).tick(null).success());
    }

    @Test void validatesPaginationAndRoleBeforeTouchingRuntime() {
        JsonObject args = new JsonObject();
        args.addProperty("limit", 513);
        assertThrows(IllegalArgumentException.class, () -> new ActionCatalog().create("jei.categories", args));
        args.addProperty("limit", 1);
        args.addProperty("offset", -1);
        assertThrows(IllegalArgumentException.class, () -> new ActionCatalog().create("jei.categories", args));
        args.addProperty("offset", 0);
        args.addProperty("role", "arbitrary");
        assertThrows(IllegalArgumentException.class, () -> new ActionCatalog().create("jei.categories", args));
    }
}
