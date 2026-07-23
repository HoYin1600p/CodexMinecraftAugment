package com.hoyin1600p.cma.diagnostic;

import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public final class RenderStackAdapter {
    private static final String IRIS_API = "net.irisshaders.iris.api.v0.IrisApi";
    private static final String IRIS = "net.coderbot.iris.Iris";
    private static final String DH_DELAYED = "com.seibel.distanthorizons.api.DhApi$Delayed";

    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("oculusLoaded", ModList.get().isLoaded("oculus"));
        result.put("distantHorizonsLoaded", ModList.get().isLoaded("distanthorizons"));
        result.put("shaders", shaderStatus());
        result.put("distantHorizons", distantHorizonsStatus());
        return result;
    }

    public Map<String, Object> shaderStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Object api = invokeStatic(IRIS_API, "getInstance");
            Object config = invoke(api, "getConfig");
            result.put("available", true);
            result.put("enabled", invoke(config, "areShadersEnabled"));
            result.put("inUse", invoke(api, "isShaderPackInUse"));

            Object irisConfig = invokeStatic(IRIS, "getIrisConfig");
            Object packName = invoke(irisConfig, "getShaderPackName");
            result.put("pack", packName instanceof Optional<?> optional
                    ? optional.map(Object::toString).orElse("")
                    : String.valueOf(packName));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            result.put("available", false);
            result.put("error", concise(exception));
        }
        return result;
    }

    public Map<String, Object> setShadersEnabled(boolean enabled) throws ReflectiveOperationException {
        Object api = invokeStatic(IRIS_API, "getInstance");
        Object config = invoke(api, "getConfig");
        invoke(config, "setShadersEnabledAndApply", new Class<?>[]{boolean.class}, enabled);
        Map<String, Object> result = new LinkedHashMap<>(shaderStatus());
        result.put("requestedEnabled", enabled);
        return result;
    }

    public Map<String, Object> reloadShaders() throws ReflectiveOperationException {
        invokeStatic(IRIS, "reload");
        return shaderStatus();
    }

    public Map<String, Object> selectShaderPack(String packName) throws ReflectiveOperationException {
        if (packName == null || packName.isBlank() || packName.length() > 255
                || packName.contains("/") || packName.contains("\\") || packName.contains("..")) {
            throw new IllegalArgumentException("Shader pack name must contain 1-255 characters");
        }
        Object config = invokeStatic(IRIS, "getIrisConfig");
        invoke(config, "setShaderPackName", new Class<?>[]{String.class}, packName);
        invoke(config, "save");
        invokeStatic(IRIS, "reload");
        Map<String, Object> result = new LinkedHashMap<>(shaderStatus());
        result.put("requestedPack", packName);
        return result;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> setShaderOption(String option, String value) throws ReflectiveOperationException {
        if (!isSafeOptionToken(option) || value == null || value.length() > 512
                || value.contains("\r") || value.contains("\n")) {
            throw new IllegalArgumentException("Invalid shader option name or value");
        }
        Object queue = invokeStatic(IRIS, "getShaderPackOptionQueue");
        if (!(queue instanceof Map<?, ?>)) {
            throw new IllegalStateException("Oculus shader option queue is unavailable");
        }
        ((Map<String, String>) queue).put(option, value);
        invokeStatic(IRIS, "reload");
        Map<String, Object> result = new LinkedHashMap<>(shaderStatus());
        result.put("option", option);
        result.put("value", value);
        return result;
    }

    public Map<String, Object> distantHorizonsStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Object graphics = dhGraphics();
            result.put("available", true);
            result.put("renderingEnabled", configValue(graphics, "renderingEnabled"));
            result.put("chunkRenderDistance", configValue(graphics, "chunkRenderDistance"));
            result.put("renderingMode", String.valueOf(configValue(graphics, "renderingMode")));
            result.put("lodOnlyMode", configValue(graphics, "lodOnlyMode"));
            Object threading = invoke(dhConfigs(), "multiThreading");
            result.put("threadCount", configValue(threading, "threadCount"));
            result.put("threadRuntimeRatio", configValue(threading, "threadRuntimeRatio"));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            result.put("available", false);
            result.put("error", concise(exception));
        }
        return result;
    }

    public Map<String, Object> setDistantHorizonsEnabled(boolean enabled) throws ReflectiveOperationException {
        Object graphics = dhGraphics();
        Object value = invoke(graphics, "renderingEnabled");
        Object accepted = invoke(value, "setValue", new Class<?>[]{Object.class}, enabled);
        Map<String, Object> result = new LinkedHashMap<>(distantHorizonsStatus());
        result.put("requestedEnabled", enabled);
        result.put("accepted", accepted);
        return result;
    }

    public Map<String, Object> rebuildDistantHorizons(int radius) {
        int bounded = Math.max(1, Math.min(radius, 64));
        String command = "/dhrefresh " + bounded;
        boolean handled = ClientCommandHandler.sendMessage(command);
        if (!handled) {
            throw new IllegalStateException("The installed Distant Horizons build did not handle " + command);
        }
        return Map.of("command", command, "radius", bounded, "clientHandled", true);
    }

    private static Object dhGraphics() throws ReflectiveOperationException {
        return invoke(dhConfigs(), "graphics");
    }

    private static Object dhConfigs() throws ReflectiveOperationException {
        Class<?> delayed = Class.forName(DH_DELAYED);
        Field configs = delayed.getField("configs");
        Object value = configs.get(null);
        if (value == null) {
            throw new IllegalStateException("Distant Horizons has not initialized its API");
        }
        return value;
    }

    private static Object configValue(Object group, String method) throws ReflectiveOperationException {
        return invoke(invoke(group, method), "getValue");
    }

    private static Object invokeStatic(String className, String method) throws ReflectiveOperationException {
        Class<?> type = Class.forName(className);
        return type.getMethod(method).invoke(null);
    }

    private static Object invoke(Object target, String method) throws ReflectiveOperationException {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static Object invoke(Object target, String method, Class<?>[] parameterTypes, Object... arguments)
            throws ReflectiveOperationException {
        Method reflected = target.getClass().getMethod(method, parameterTypes);
        return reflected.invoke(target, arguments);
    }

    private static boolean isSafeOptionToken(String value) {
        return value != null && value.matches("[A-Za-z0-9_.-]{1,128}");
    }

    private static String concise(Throwable throwable) {
        Throwable cause = throwable.getCause() == null ? throwable : throwable.getCause();
        return cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
    }
}
