package com.hoyin1600p.cma.edition.neoforge;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;

/** Keep client classes out of the dedicated-server entrypoint's type signature (FML 2.0 @Mod has no dist attribute). */
@Mod("cma")
public final class CmaNeoForge {
    public CmaNeoForge() {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            CmaNeoForgeClient.initialize();
        }
    }
}
