package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.RenderedTextHooks;
import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Item icons and tooltip scope of the Minecraft 1.21.6+ GUI. HEAD/RETURN observation only. */
@Mixin(GuiGraphics.class)
public abstract class GuiGraphicsCaptureMixin {
    @Inject(method = "renderItem(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;III)V",
            at = @At("HEAD"))
    private void cma$captureItem(LivingEntity owner, Level level, ItemStack stack, int x, int y, int seed,
                                 CallbackInfo callback) {
        if (RenderedTextLog.recording()) {
            RenderedTextHooks.item(stack, x, y, ((GuiGraphics) (Object) this).pose());
        }
    }

    @Inject(method = "renderTooltip+", at = @At("HEAD"))
    private void cma$tooltipStart(CallbackInfo callback) {
        RenderedTextLog.tooltipStart();
    }

    @Inject(method = "renderTooltip+", at = @At("RETURN"))
    private void cma$tooltipEnd(CallbackInfo callback) {
        RenderedTextLog.tooltipEnd();
    }
}
