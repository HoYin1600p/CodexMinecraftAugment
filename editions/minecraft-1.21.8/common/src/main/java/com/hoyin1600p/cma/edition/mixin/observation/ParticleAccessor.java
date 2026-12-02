package com.hoyin1600p.cma.edition.mixin.observation;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Position, colour and age of a live particle for {@code observe.particles}. */
@Mixin(Particle.class)
public interface ParticleAccessor {
    @Accessor("x")
    double cma$x();

    @Accessor("y")
    double cma$y();

    @Accessor("z")
    double cma$z();

    @Accessor("rCol")
    float cma$red();

    @Accessor("gCol")
    float cma$green();

    @Accessor("bCol")
    float cma$blue();

    @Accessor("age")
    int cma$age();
}
