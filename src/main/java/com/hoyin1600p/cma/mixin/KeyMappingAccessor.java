package com.hoyin1600p.cma.mixin;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(KeyMapping.class)
public interface KeyMappingAccessor {
    @Accessor("clickCount") int cma$getClickCount();

    @Accessor("clickCount") void cma$setClickCount(int value);
}
