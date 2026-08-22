package com.hoyin1600p.cma.inventory;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InventoryServiceTest {
    @Test
    void exposesCompleteNestedNbtIncludingInternalSelection() {
        CompoundTag root = new CompoundTag();
        CompoundTag index = new CompoundTag();
        index.putInt("SelectedSlot", 7);
        index.putLong("ShardCount", 123L);
        ListTag relics = new ListTag();
        relics.add(StringTag.valueOf("the_vault:time_acceleration"));
        index.put("Relics", relics);
        root.put("TemporalIndexData", index);

        Map<String, Object> structured = InventoryService.structuredNbt(root);
        Map<?, ?> data = (Map<?, ?>) structured.get("TemporalIndexData");
        assertEquals(7, data.get("SelectedSlot"));
        assertEquals(123L, data.get("ShardCount"));
        assertEquals(List.of("the_vault:time_acceleration"), data.get("Relics"));
    }
}
