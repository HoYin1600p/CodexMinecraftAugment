package com.hoyin1600p.cma.edition.observation;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Screenshot;
import java.util.function.Consumer;

/** 1.21.5+ performs GPU readback asynchronously via callback; the consumer owns the image. */
public final class CaptureCompat {
    private CaptureCompat() { }

    public static void takeScreenshot(RenderTarget target, Consumer<NativeImage> consumer) {
        Screenshot.takeScreenshot(target, consumer);
    }
}
