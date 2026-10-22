package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.observation.SoundRecorder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Records every sound the client starts (client-side, server-sent, positioned and UI) for {@code observe.sounds}.
 * It runs at the end of play, after the instance is resolved, so volume and pitch include the sound's own variation.
 * 26.x names the target by method name and takes CallbackInfoReturnable because play returns a PlayResult there (void before 26.1); it also reads getIdentifier.
 */
@Mixin(SoundEngine.class)
public abstract class SoundEngineRecordingMixin {
    @Inject(method = "play", at = @At("RETURN"))
    private void cma$recordSound(SoundInstance instance, CallbackInfoReturnable<?> callback) {
        SoundRecorder recorder = SoundRecorder.get();
        if (!recorder.recording() || instance == null) {
            return;
        }
        try {
            float volume;
            float pitch;
            try {
                volume = instance.getVolume();
                pitch = instance.getPitch();
            } catch (RuntimeException unresolved) {
                // An instance the engine never resolved (audio not loaded) has no sound variation to sample.
                volume = -1.0F;
                pitch = -1.0F;
            }
            Minecraft minecraft = Minecraft.getInstance();
            long gameTime = minecraft.level == null ? -1L : minecraft.level.getGameTime();
            recorder.record(String.valueOf(instance.getIdentifier()), instance.getSource().getName(),
                    instance.getX(), instance.getY(), instance.getZ(), volume, pitch, gameTime);
        } catch (RuntimeException ignored) {
            // Recording must never disturb the sound path.
        }
    }
}
