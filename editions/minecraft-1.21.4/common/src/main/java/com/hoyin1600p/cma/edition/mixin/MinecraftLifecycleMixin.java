package com.hoyin1600p.cma.edition.mixin;
import com.hoyin1600p.cma.edition.client.ClientLifecycle;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Minecraft.class)
public abstract class MinecraftLifecycleMixin {
    @Inject(method = "destroy", at = @At("HEAD"))
    private void cma$shutdown(CallbackInfo callback) { ClientLifecycle.stop((Minecraft) (Object) this); }
}
