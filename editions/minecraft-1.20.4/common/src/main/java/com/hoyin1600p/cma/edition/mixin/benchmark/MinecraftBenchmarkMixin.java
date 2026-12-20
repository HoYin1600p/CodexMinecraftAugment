package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftBenchmarkMixin {
    @Inject(method = "tick", at = @At("HEAD"), require = 0)
    private void cma$benchmarkTickStart(CallbackInfo callback) {
        BenchmarkInstrumentation.clientTickStart();
    }

    @Inject(method = "tick", at = @At("RETURN"), require = 0)
    private void cma$benchmarkTickEnd(CallbackInfo callback) {
        BenchmarkInstrumentation.clientTickEnd();
    }
}
