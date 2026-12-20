package com.hoyin1600p.cma.edition.forge;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;

/** Keep client classes out of the dedicated-server entrypoint's type signature. */
@Mod("cma")
public final class CmaForge {
    public CmaForge() {
        DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> CmaForgeClient::initialize);
    }
}
