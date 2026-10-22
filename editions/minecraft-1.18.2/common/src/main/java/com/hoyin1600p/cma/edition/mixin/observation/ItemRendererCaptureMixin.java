package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.RenderedTextHooks;
import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** GUI item icons, including those custom screens draw outside vanilla slots. HEAD-only observation. */
@Mixin(ItemRenderer.class)
public abstract class ItemRendererCaptureMixin {
    @Inject(method = "renderGuiItem(Lnet/minecraft/world/item/ItemStack;IILnet/minecraft/client/resources/model/BakedModel;)V",
            at = @At("HEAD"))
    private void cma$captureItem(ItemStack stack, int x, int y, BakedModel model, CallbackInfo callback) {
        if (RenderedTextLog.recording()) RenderedTextHooks.item(stack, x, y);
    }
}
