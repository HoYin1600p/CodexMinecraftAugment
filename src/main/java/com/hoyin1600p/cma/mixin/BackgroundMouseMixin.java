package com.hoyin1600p.cma.mixin;
import com.hoyin1600p.cma.control.BackgroundInput;
import com.hoyin1600p.cma.control.MouseGrabPolicy;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public abstract class BackgroundMouseMixin {
    @Inject(method="grabMouse",at=@At("HEAD"),cancellable=true)
    private void cma$noNativeGrab(CallbackInfo ci) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean focused = minecraft != null && minecraft.isWindowActive();
        if (MouseGrabPolicy.shouldSuppress(focused, BackgroundInput.isolated())) {
            ci.cancel();
        }
    }
    @Inject(method="turnPlayer",at=@At("HEAD"),cancellable=true)
    private void cma$noPhysicalLook(CallbackInfo ci) { if (BackgroundInput.isolated()) ci.cancel(); }
    @Inject(method="onMove",at=@At("HEAD"),cancellable=true)
    private void cma$noPhysicalMove(long window,double x,double y,CallbackInfo ci) {
        if (BackgroundInput.suppressPhysical()) ci.cancel();
    }
    @Inject(method="onPress",at=@At("HEAD"),cancellable=true)
    private void cma$physicalButton(long window,int button,int action,int modifiers,CallbackInfo ci) {
        if (BackgroundInput.suppressPhysical()) { if (action==1) BackgroundInput.takeover(); ci.cancel(); }
    }
    @Inject(method="onScroll",at=@At("HEAD"),cancellable=true)
    private void cma$physicalScroll(long window,double x,double y,CallbackInfo ci) {
        if (BackgroundInput.suppressPhysical()) { BackgroundInput.takeover(); ci.cancel(); }
    }
}
