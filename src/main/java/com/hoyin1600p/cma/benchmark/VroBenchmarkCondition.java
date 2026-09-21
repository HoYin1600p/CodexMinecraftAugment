package com.hoyin1600p.cma.benchmark;

import net.minecraftforge.fml.ModList;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

final class VroBenchmarkCondition {
    private static final String CONFIG_CLASS =
            "dev.hoyin1600p.vault_render_optimization.config.ClientOptimizationConfig";

    private VroBenchmarkCondition() {
    }

    static boolean available() {
        return ModList.get().isLoaded("vault_render_optimization") && Holder.METHODS != null;
    }

    static boolean enabled() {
        Methods methods = requireMethods();
        try {
            return !(boolean) methods.compareModeEnabled.invoke(null);
        } catch (IllegalAccessException | InvocationTargetException exception) {
            throw new IllegalStateException("Could not read VRO Compare Mode", exception);
        }
    }

    static void setEnabled(boolean enabled) {
        Methods methods = requireMethods();
        try {
            methods.setCompareMode.invoke(null, !enabled);
        } catch (IllegalAccessException | InvocationTargetException exception) {
            throw new IllegalStateException("Could not change VRO Compare Mode", exception);
        }
        if (enabled() != enabled) throw new IllegalStateException("VRO did not enter the requested benchmark state");
    }

    private static Methods requireMethods() {
        if (Holder.METHODS == null) throw new IllegalStateException("VRO comparison integration is unavailable");
        return Holder.METHODS;
    }

    private static final class Holder {
        private static final Methods METHODS = findMethods();

        private static Methods findMethods() {
            try {
                Class<?> config = Class.forName(CONFIG_CLASS, false, VroBenchmarkCondition.class.getClassLoader());
                return new Methods(config.getMethod("compareModeEnabled"),
                        config.getMethod("setCompareMode", boolean.class));
            } catch (ClassNotFoundException | NoSuchMethodException | LinkageError ignored) {
                return null;
            }
        }
    }

    private record Methods(Method compareModeEnabled, Method setCompareMode) {
    }
}
