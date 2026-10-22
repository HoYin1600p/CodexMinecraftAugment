package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.observation.ParticleCensus;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Remembers which particle type made each particle, because the engine only keeps render types. Observation only. */
@Mixin(ParticleEngine.class)
public abstract class ParticleCreationMixin {
    @Inject(method = "createParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;",
            at = @At("RETURN"))
    private void cma$rememberType(ParticleOptions options, double x, double y, double z, double xd, double yd, double zd,
                                  CallbackInfoReturnable<Particle> callback) {
        Particle particle = callback.getReturnValue();
        if (particle == null || options == null) {
            return;
        }
        try {
            ParticleCensus.remember(particle, String.valueOf(BuiltInRegistries.PARTICLE_TYPE.getKey(options.getType())));
        } catch (RuntimeException ignored) {
            // The census falls back to the particle class name; never disturb particle creation.
        }
    }
}
