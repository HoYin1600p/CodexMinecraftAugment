package com.hoyin1600p.cma.edition.mixin.observation;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Queue;

/** The live particles of one group (26.1.2 also has getAll(), which 26.2 and 26.3 removed, so read the field). */
@Mixin(ParticleGroup.class)
public interface ParticleGroupAccessor {
    @Accessor("particles")
    Queue<Particle> cma$particles();
}
