package com.hoyin1600p.cma.edition.mixin.world;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Runs the game's own middle-click pick code for {@code world.pick_block}. Minecraft 26.1.2, 26.2 and 26.3 all name it
 * {@code pickBlockOrEntity()}; it sends the server pick packet (Forge fires its pick-block input event first).
 */
@Mixin(Minecraft.class)
public interface MinecraftPickBlockInvoker {
    @Invoker("pickBlockOrEntity")
    void cma$pickBlockOrEntity();
}
