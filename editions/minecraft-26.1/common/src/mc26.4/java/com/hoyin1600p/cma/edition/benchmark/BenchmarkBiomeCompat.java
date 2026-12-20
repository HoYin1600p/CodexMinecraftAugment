package com.hoyin1600p.cma.edition.benchmark;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;

/** Biome lookup adapter for Minecraft 26.4+ ({@code getBiome(BlockPos)} replaced by {@code getBiome(int, int, int)}). */
final class BenchmarkBiomeCompat {
    private BenchmarkBiomeCompat() {
    }

    static String biomeId(ClientLevel level, BlockPos pos) {
        return level.getBiome(pos.getX(), pos.getY(), pos.getZ()).unwrapKey()
                .map(key -> key.identifier().toString())
                .orElse("unknown");
    }
}
