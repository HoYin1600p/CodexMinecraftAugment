package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.RenderedTextHooks;
import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Item icons and the tooltip scope of the Minecraft 26.x GUI. HEAD/RETURN observation only.
 * <ul>
 * <li>Every public {@code item}/{@code fakeItem} overload converges on the private
 * {@code item(LivingEntity, Level, ItemStack, int, int, int)}, the one place the stack is still known (the submitted
 * GuiItemRenderState only keeps a baked model).</li>
 * <li>Every tooltip (deferred screen tooltips, NeoForge and Forge item tooltips) is drawn by {@code tooltip(...)}.
 * The parameter list differs (26.1.2/26.2: 6 parameters, 26.3: 7, and NeoForge/Forge add an ItemStack overload that
 * the vanilla one delegates to, while deferred tooltips call the loader overload directly), so the hook matches
 * every overload by name ({@code tooltip+}); nested overloads raise and lower the depth symmetrically.</li>
 * </ul>
 */
@Mixin(GuiGraphicsExtractor.class)
public abstract class GuiGraphicsCaptureMixin {
    @Inject(method = "item(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;III)V",
            at = @At("HEAD"))
    private void cma$captureItem(LivingEntity owner, Level level, ItemStack stack, int x, int y, int seed,
                                 CallbackInfo callback) {
        if (RenderedTextLog.recording()) {
            RenderedTextHooks.item(stack, x, y, ((GuiGraphicsExtractor) (Object) this).pose());
        }
    }

    @Inject(method = "tooltip+", at = @At("HEAD"))
    private void cma$tooltipStart(CallbackInfo callback) {
        RenderedTextLog.tooltipStart();
    }

    @Inject(method = "tooltip+", at = @At("RETURN"))
    private void cma$tooltipEnd(CallbackInfo callback) {
        RenderedTextLog.tooltipEnd();
    }
}
