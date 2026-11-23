package com.hoyin1600p.cma.edition.clientsettings;

import com.google.gson.JsonParser;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ClientSettingsSchemaTest {
    @Test
    void preservesForgeSettingNamesAndRanges() {
        var catalog = ActionCatalog.standard();
        for (String action : List.of("client.fullscreen", "client.render_distance", "client.video_settings", "client.reload_resources")) {
            assertFalse(catalog.isReadOnly(action));
            assertNotNull(catalog.schema(action));
        }
        var arguments = catalog.schema("client.video_settings").arguments();
        assertEquals(List.of("vsync", "frameLimit"), arguments.stream().map(value -> value.name()).toList());
        assertEquals(10.0, arguments.get(1).minimum());
        assertEquals(260.0, arguments.get(1).maximum());
        assertNotNull(catalog.create("client.video_settings", JsonParser.parseString("{\"vsync\":false,\"frameLimit\":260}").getAsJsonObject()));
        assertThrows(IllegalArgumentException.class, () -> catalog.create("client.render_distance",
                JsonParser.parseString("{\"chunks\":65}").getAsJsonObject()));
    }

    @Test
    void guiScaleTakesAutoOrAPositiveScale() {
        var catalog = ActionCatalog.standard();
        assertFalse(catalog.isReadOnly("client.gui_scale"));
        var arguments = catalog.schema("client.gui_scale").arguments();
        assertEquals(List.of("scale"), arguments.stream().map(value -> value.name()).toList());
        assertEquals(0.0, arguments.get(0).minimum());
        assertTrue(catalog.create("client.gui_scale", JsonParser.parseString("{\"scale\":0}").getAsJsonObject())
                .describe().contains("Auto"));
        assertNotNull(catalog.create("client.gui_scale", JsonParser.parseString("{\"scale\":3}").getAsJsonObject()));
        assertThrows(IllegalArgumentException.class, () -> catalog.create("client.gui_scale",
                JsonParser.parseString("{\"scale\":-1}").getAsJsonObject()));
        assertThrows(IllegalArgumentException.class, () -> catalog.create("client.gui_scale",
                JsonParser.parseString("{}").getAsJsonObject()));
    }
}
