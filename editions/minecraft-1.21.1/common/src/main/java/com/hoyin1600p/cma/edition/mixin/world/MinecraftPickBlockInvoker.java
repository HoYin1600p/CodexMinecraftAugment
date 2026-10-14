package com.hoyin1600p.cma.edition.mixin.world;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Runs the game's own middle-click pick-block code for {@code world.pick_block}. */
@Mixin(Minecraft.class)
public interface MinecraftPickBlockInvoker {
    @Invoker("pickBlock")
    void cma$pickBlock();
}
