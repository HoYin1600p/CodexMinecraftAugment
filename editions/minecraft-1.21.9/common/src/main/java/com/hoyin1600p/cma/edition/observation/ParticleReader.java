package com.hoyin1600p.cma.edition.observation;

import com.hoyin1600p.cma.edition.mixin.observation.ParticleAccessor;
import com.hoyin1600p.cma.edition.mixin.observation.ParticleEngineAccessor;
import com.hoyin1600p.cma.edition.mixin.observation.ParticleGroupAccessor;
import com.hoyin1600p.cma.edition.mixin.observation.SingleQuadParticleAccessor;
import com.hoyin1600p.cma.observation.ParticleCensus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;

import java.util.ArrayList;
import java.util.List;

/** Reads live particles of the client's particle engine in Minecraft 1.21.9+. */
public final class ParticleReader {
    private ParticleReader() {
    }

    public static List<ParticleCensus.Sample> samples(Minecraft minecraft) {
        List<ParticleCensus.Sample> samples = new ArrayList<>();
        for (ParticleGroup<?> group : ((ParticleEngineAccessor) minecraft.particleEngine).cma$particleGroups().values()) {
            for (Particle particle : ((ParticleGroupAccessor) group).cma$particles()) {
                ParticleAccessor fields = (ParticleAccessor) particle;
                float red = 1.0F;
                float green = 1.0F;
                float blue = 1.0F;
                if (particle instanceof SingleQuadParticle) {
                    SingleQuadParticleAccessor colour = (SingleQuadParticleAccessor) particle;
                    red = colour.cma$red();
                    green = colour.cma$green();
                    blue = colour.cma$blue();
                }
                samples.add(new ParticleCensus.Sample(ParticleCensus.typeOf(particle, particle.getClass().getSimpleName()),
                        fields.cma$x(), fields.cma$y(), fields.cma$z(), red, green, blue, fields.cma$age()));
            }
        }
        return samples;
    }
}
