package com.hoyin1600p.cma.edition.mixin.input;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Placeholder for the optional overlay polling hooks of the GLFW-based versions. Minecraft 26.3 has no GLFW window, so
 * there is no GLFW polling to redirect; the pseudo mixin stays registered so every version shares one mixin list.
 */
@Pseudo
@Mixin(targets = "imgui.glfw.ImGuiImplGlfw", remap = false)
abstract class AxiomImGuiGlfwPollMixin {
}
