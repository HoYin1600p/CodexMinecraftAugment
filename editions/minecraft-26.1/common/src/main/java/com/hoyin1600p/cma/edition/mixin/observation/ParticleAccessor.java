package com.hoyin1600p.cma.edition.mixin.observation;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Position and age of a live particle for {@code observe.particles}; the colour lives on SingleQuadParticle in 26.x. */
@Mixin(Particle.class)
public interface ParticleAccessor {
    @Accessor("x")
    double cma$x();

    @Accessor("y")
    double cma$y();

    @Accessor("z")
    double cma$z();

    @Accessor("age")
    int cma$age();
}
