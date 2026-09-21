package com.hoyin1600p.cma.mixin;
import com.hoyin1600p.cma.control.BackgroundInput;
import net.minecraft.client.Options;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(GameRenderer.class)
public abstract class BackgroundFocusMixin {
    @Redirect(method="render",at=@At(value="FIELD",target="Lnet/minecraft/client/Options;pauseOnLostFocus:Z"))
    private boolean cma$backgroundPause(Options options) {
        return !BackgroundInput.isolated() && options.pauseOnLostFocus;
    }
}
