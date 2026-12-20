package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.edition.screens.WorldCreationBridge;
import com.hoyin1600p.cma.edition.screens.WorldCreationOptions;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldGenSettingsComponent;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenMixin implements WorldCreationBridge {
    @Shadow private EditBox nameEdit;
    @Shadow private boolean commands;
    @Shadow private boolean commandsChanged;
    @Shadow public boolean hardCore;
    @Shadow @Final public WorldGenSettingsComponent worldGenSettingsComponent;

    @Shadow protected abstract void updateResultFolder();

    @Unique private WorldCreationOptions cma$options;

    @Override
    public void cma$creationOptions(WorldCreationOptions options) {
        cma$options = options;
        if (options == null) {
            return;
        }
        if (nameEdit != null) {
            nameEdit.setValue(options.name());
        }
        updateResultFolder();
        hardCore = options.gameMode().equals("hardcore");
        commands = options.cheats();
        commandsChanged = true;

        WorldCreationContext ctx = worldGenSettingsComponent.settings();
        long resolvedSeed = WorldGenSettings.parseSeed(options.seed())
                .orElseGet(() -> ctx.worldGenSettings().seed());
        ResourceKey<WorldPreset> presetKey = switch (options.worldType()) {
            case "flat" -> WorldPresets.FLAT;
            case "large_biomes" -> WorldPresets.LARGE_BIOMES;
            case "amplified" -> WorldPresets.AMPLIFIED;
            case "debug" -> WorldPresets.DEBUG;
            default -> WorldPresets.NORMAL;
        };
        Holder<WorldPreset> preset = ctx.registryAccess()
                .registryOrThrow(Registry.WORLD_PRESET_REGISTRY)
                .getHolderOrThrow(presetKey);
        WorldGenSettings newGen = preset.value().createWorldGenSettings(
                resolvedSeed, options.generateStructures(), false);
        ((WorldGenSettingsComponentAccessor) worldGenSettingsComponent).cma$setSettings(ctx.withSettings(newGen));
    }

    @Override
    @Invoker("onCreate")
    public abstract void cma$requestCreation();

    @Inject(method = "createLevelSettings", at = @At("RETURN"), cancellable = true)
    private void cma$levelSettings(boolean debug, CallbackInfoReturnable<LevelSettings> callback) {
        if (cma$options != null && !debug) {
            LevelSettings settings = callback.getReturnValue();
            boolean hardcore = cma$options.gameMode().equals("hardcore");
            callback.setReturnValue(new LevelSettings(
                    cma$options.name(),
                    hardcore ? GameType.SURVIVAL : GameType.byName(cma$options.gameMode()),
                    hardcore,
                    settings.difficulty(),
                    cma$options.cheats(),
                    settings.gameRules(),
                    settings.getDataPackConfig()));
        }
    }
}