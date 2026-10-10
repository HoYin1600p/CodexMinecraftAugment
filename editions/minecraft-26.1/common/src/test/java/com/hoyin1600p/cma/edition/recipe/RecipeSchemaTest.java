package com.hoyin1600p.cma.edition.recipe;

import com.google.gson.JsonParser;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RecipeSchemaTest {
    @Test
    void preservesForgeArgumentsAndCraftBounds() {
        var catalog = ActionCatalog.standard();
        assertTrue(catalog.isReadOnly("recipe.search"));
        assertTrue(catalog.isReadOnly("recipe.plan"));
        assertFalse(catalog.isReadOnly("recipe.craft"));
        for (String action : List.of("recipe.plan", "recipe.craft")) {
            var args = catalog.schema(action).arguments();
            assertEquals(List.of("item", "count", "recipeId"), args.stream().map(value -> value.name()).toList());
            assertEquals(1, args.get(1).defaultValue());
            assertEquals("", args.get(2).defaultValue());
            assertEquals(1.0, args.get(1).minimum());
            assertNull(args.get(1).maximum());
        }
        assertThrows(IllegalArgumentException.class, () -> catalog.create("recipe.craft",
                JsonParser.parseString("{\"item\":\"minecraft:stone\",\"count\":4097}").getAsJsonObject()));
    }
}
