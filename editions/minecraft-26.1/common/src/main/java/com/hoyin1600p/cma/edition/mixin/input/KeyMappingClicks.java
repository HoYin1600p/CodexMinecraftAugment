package com.hoyin1600p.cma.edition.mixin.input;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(KeyMapping.class)
public interface KeyMappingClicks {
    @Accessor("clickCount") int cma$getClickCount();
    @Accessor("clickCount") void cma$setClickCount(int count);
}
