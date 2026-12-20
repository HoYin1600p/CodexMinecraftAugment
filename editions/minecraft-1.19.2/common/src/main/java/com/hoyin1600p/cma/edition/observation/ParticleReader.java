package com.hoyin1600p.cma.edition.observation;

import com.hoyin1600p.cma.edition.mixin.observation.ParticleAccessor;
import com.hoyin1600p.cma.edition.mixin.observation.ParticleEngineAccessor;
import com.hoyin1600p.cma.observation.ParticleCensus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

/** Reads the live particles of the client's particle engine for {@code observe.particles}. */
public final class ParticleReader {
    private ParticleReader() {
    }

    /** Must run on the client thread, which is also the render thread, so no queue is read while it is drawn. */
    public static List<ParticleCensus.Sample> samples(Minecraft minecraft) {
        List<ParticleCensus.Sample> samples = new ArrayList<>();
        for (Queue<Particle> queue : ((ParticleEngineAccessor) minecraft.particleEngine).cma$particles().values()) {
            for (Particle particle : queue) {
                ParticleAccessor fields = (ParticleAccessor) particle;
                samples.add(new ParticleCensus.Sample(ParticleCensus.typeOf(particle, particle.getClass().getSimpleName()),
                        fields.cma$x(), fields.cma$y(), fields.cma$z(),
                        fields.cma$red(), fields.cma$green(), fields.cma$blue(), fields.cma$age()));
            }
        }
        return samples;
    }
}
