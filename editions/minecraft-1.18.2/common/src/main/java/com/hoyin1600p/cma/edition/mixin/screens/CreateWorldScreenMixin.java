package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.edition.screens.WorldCreationBridge;
import com.hoyin1600p.cma.edition.screens.WorldCreationFactory;
import com.hoyin1600p.cma.edition.screens.WorldCreationOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Typed legacy creation path without changing unrelated user-created worlds. */
@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenMixin implements WorldCreationBridge {
    @Unique private WorldCreationOptions cma$options;
    @Override public void cma$creationOptions(WorldCreationOptions options) { cma$options = options; }
    @Override public void cma$requestCreation() {
        if (cma$options == null) throw new IllegalStateException("No CMA creation options supplied");
        WorldCreationFactory.request(Minecraft.getInstance(), cma$options);
    }
}
