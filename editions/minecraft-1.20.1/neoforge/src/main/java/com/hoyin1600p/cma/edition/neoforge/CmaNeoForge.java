package com.hoyin1600p.cma.edition.neoforge;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;

/** Keep client classes out of the dedicated-server entrypoint's type signature (NeoForge 47.1 uses Forge 47 FML). */
@Mod("cma")
public final class CmaNeoForge {
    @SuppressWarnings("removal") // Forge 47.1 / NeoForge 47.1 marks DistExecutor for removal; safe client-guard pattern
    public CmaNeoForge() {
        DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> CmaNeoForgeClient::initialize);
    }
}
