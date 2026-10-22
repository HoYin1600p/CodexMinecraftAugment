package com.hoyin1600p.cma.edition.observation;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InventoryObservationTest {
    @Test
    void copiesNestedCustomDataWithoutExposingMutableTags() {
        CompoundTag nested = new CompoundTag();
        nested.putString("name", "quoted \"text\"");
        CompoundTag tag = new CompoundTag();
        tag.put("nested", nested);
        tag.putInt("count", 12);
        tag.put("array", new IntArrayTag(new int[]{1, 2}));
        Map<String, Object> snapshot = InventoryObservation.structuredNbt(tag);
        nested.putString("name", "changed");
        assertEquals(Map.of("name", "quoted \"text\""), snapshot.get("nested"));
        assertEquals(12, snapshot.get("count"));
        assertEquals(List.of(1, 2), snapshot.get("array"));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put("extra", 1));
    }

    @Test
    void preservesListsAndStringValuesInsteadOfSnbtEscapes() {
        ListTag values = new ListTag();
        values.add(StringTag.valueOf("line\nnext"));
        CompoundTag tag = new CompoundTag();
        tag.put("values", values);
        assertEquals(List.of("line\nnext"), InventoryObservation.structuredNbt(tag).get("values"));
    }
}
