package com.hoyin1600p.cma.edition.mixin.observation;

import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Colour of a sprite (quad) particle; in 26.x only SingleQuadParticle carries rCol/gCol/bCol. */
@Mixin(SingleQuadParticle.class)
public interface SingleQuadParticleAccessor {
    @Accessor("rCol")
    float cma$red();

    @Accessor("gCol")
    float cma$green();

    @Accessor("bCol")
    float cma$blue();
}
