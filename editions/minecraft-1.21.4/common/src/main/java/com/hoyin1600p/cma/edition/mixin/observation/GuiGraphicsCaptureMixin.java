package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.RenderedTextHooks;
import com.hoyin1600p.cma.observation.RenderedTextLog;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * GUI item icons (every renderItem and renderFakeItem overload ends in the seven-argument renderItem) and the tooltip
 * scope (every tooltip path renders through 6-arg renderTooltipInternal in 1.21.4). Observation only.
 */
@Mixin(GuiGraphics.class)
public abstract class GuiGraphicsCaptureMixin {
    @Shadow
    public abstract PoseStack pose();

    @Inject(method = "renderItem(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;IIII)V",
            at = @At("HEAD"))
    private void cma$captureItem(LivingEntity entity, Level level, ItemStack stack, int x, int y, int seed,
                                 int guiOffset, CallbackInfo callback) {
        if (RenderedTextLog.recording()) RenderedTextHooks.item(stack, x, y, pose().last().pose());
    }

    @Inject(method = "renderTooltipInternal(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/ResourceLocation;)V",
            at = @At("HEAD"))
    private void cma$tooltipStart(Font font, List<ClientTooltipComponent> components, int x, int y,
                                  ClientTooltipPositioner positioner, ResourceLocation tooltipStyle,
                                  CallbackInfo callback) {
        RenderedTextLog.tooltipStart();
    }

    @Inject(method = "renderTooltipInternal(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/ResourceLocation;)V",
            at = @At("RETURN"))
    private void cma$tooltipEnd(Font font, List<ClientTooltipComponent> components, int x, int y,
                                ClientTooltipPositioner positioner, ResourceLocation tooltipStyle,
                                CallbackInfo callback) {
        RenderedTextLog.tooltipEnd();
    }
}
