package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.edition.screens.WorldCreationBridge;
import com.hoyin1600p.cma.edition.screens.WorldCreationOptions;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenMixin implements WorldCreationBridge {
    @Unique private WorldCreationOptions cma$options;

    @Override public void cma$creationOptions(WorldCreationOptions options) { cma$options = options; }
    @Override @Invoker("onCreate") public abstract void cma$requestCreation();

    @Inject(method = "createLevelSettings", at = @At("RETURN"), cancellable = true)
    private void cma$levelSettings(boolean debug, CallbackInfoReturnable<LevelSettings> callback) {
        if (cma$options != null) {
            LevelSettings settings = callback.getReturnValue();
            callback.setReturnValue(new LevelSettings(settings.levelName(), GameType.byName(cma$options.gameMode()),
                    settings.difficultySettings(), cma$options.cheats(), settings.dataConfiguration()));
        }
    }

    @ModifyArg(method = "onCreate", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/levelgen/WorldGenSettings;<init>(Lnet/minecraft/world/level/levelgen/WorldOptions;Lnet/minecraft/world/level/levelgen/WorldDimensions;)V"), index = 0)
    private WorldOptions cma$structures(WorldOptions options) {
        return cma$options == null ? options : options.withStructures(cma$options.generateStructures());
    }
}
