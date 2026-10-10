package com.hoyin1600p.cma.edition.screens;

import net.minecraft.FileUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import java.util.LinkedHashMap;
import java.util.Map;

/** The same vanilla createLevel route used by the Forge 1.18.2 edition. */
public final class WorldCreationFactory {
    private WorldCreationFactory() { }
    public static Map<String, Object> request(Minecraft minecraft, WorldCreationOptions options) {
        if (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer())
            throw new IllegalStateException("World creation requires an idle client");
        String folder;
        try { folder = FileUtil.findAvailableName(minecraft.getLevelSource().getBaseDir(), options.name(), ""); }
        catch (java.io.IOException exception) { throw new IllegalStateException("Could not pick a save folder", exception); }
        RegistryAccess.Frozen registries = RegistryAccess.BUILTIN.get();
        long seed = WorldGenSettings.parseSeed(options.seed()).orElseGet(() -> new java.util.Random().nextLong());
        Registry<net.minecraft.world.level.biome.Biome> biomes = registries.registryOrThrow(Registry.BIOME_REGISTRY);
        Registry<StructureSet> structures = registries.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY);
        ChunkGenerator generator = switch (options.worldType()) {
            case "flat" -> new FlatLevelSource(structures, FlatLevelGeneratorSettings.getDefault(biomes, structures));
            case "debug" -> new DebugLevelSource(structures, biomes);
            case "large_biomes" -> WorldGenSettings.makeOverworld(registries, seed, NoiseGeneratorSettings.LARGE_BIOMES);
            case "amplified" -> WorldGenSettings.makeOverworld(registries, seed, NoiseGeneratorSettings.AMPLIFIED);
            default -> WorldGenSettings.makeDefaultOverworld(registries, seed);
        };
        WorldGenSettings generation = new WorldGenSettings(seed, options.generateStructures(), false,
                WorldGenSettings.withOverworld(registries.registryOrThrow(Registry.DIMENSION_TYPE_REGISTRY),
                        DimensionType.defaultDimensions(registries, seed), generator));
        boolean hardcore = options.gameMode().equals("hardcore");
        boolean cheats = !hardcore && options.cheats();
        LevelSettings settings = new LevelSettings(options.name(), hardcore ? GameType.SURVIVAL : GameType.byName(options.gameMode()),
                hardcore, hardcore ? Difficulty.HARD : Difficulty.NORMAL, cheats, new GameRules(), DataPackConfig.DEFAULT);
        minecraft.tell(() -> minecraft.createLevel(folder, settings, registries, generation));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", options.name()); data.put("folderId", folder); data.put("worldType", options.worldType());
        data.put("gameMode", options.gameMode()); data.put("cheats", cheats); data.put("generateStructures", options.generateStructures());
        data.put("seed", seed); data.put("nextStep", "wait.world");
        return data;
    }
}
