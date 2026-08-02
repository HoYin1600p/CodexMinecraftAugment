package com.hoyin1600p.cma.benchmark;

import net.minecraftforge.fml.ModList;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

public final class VHBenchmarkAdapter {
    private static final String MOD_ID = "vhbenchmark";
    private static final String API_CLASS = "com.vhbenchmark.api.VHBenchmarkAutomation";

    public boolean available() {
        return ModList.get().isLoaded(MOD_ID) && methods() != null;
    }

    public Map<String, Object> status() {
        return invokeMap(requireMethods().status);
    }

    public Map<String, Object> configure(Map<String, Object> settings) {
        return invokeMap(requireMethods().configure, settings);
    }

    public String start(String mode, String profile, int count, String routeFile) {
        return invokeString(requireMethods().start, mode, profile, count, routeFile == null ? "" : routeFile);
    }

    public String abort() {
        return invokeString(requireMethods().abort);
    }

    public String disable() {
        return invokeString(requireMethods().disable);
    }

    private Methods requireMethods() {
        Methods value = methods();
        if (value == null) {
            throw new IllegalStateException(
                    "VH Benchmark automation API is unavailable; install VH Benchmark 0.2.1 or newer"
            );
        }
        return value;
    }

    private Methods methods() {
        return Holder.METHODS;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> invokeMap(Method method, Object... arguments) {
        Object value = invoke(method, arguments);
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalStateException("VH Benchmark API returned an invalid structured response");
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((key, item) -> copy.put(String.valueOf(key), item));
        return copy;
    }

    private static String invokeString(Method method, Object... arguments) {
        Object value = invoke(method, arguments);
        return value == null ? "" : value.toString();
    }

    private static Object invoke(Method method, Object... arguments) {
        try {
            return method.invoke(null, arguments);
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("Unable to access VH Benchmark automation API", exception);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            throw new IllegalStateException("VH Benchmark automation API failed: " + cause, cause);
        }
    }

    private static final class Holder {
        private static final Methods METHODS = discover();

        private static Methods discover() {
            try {
                Class<?> api = Class.forName(API_CLASS, false, VHBenchmarkAdapter.class.getClassLoader());
                return new Methods(
                        api.getMethod("status"),
                        api.getMethod("configure", Map.class),
                        api.getMethod("start", String.class, String.class, int.class, String.class),
                        api.getMethod("abort"),
                        api.getMethod("disable")
                );
            } catch (ClassNotFoundException | NoSuchMethodException | LinkageError ignored) {
                return null;
            }
        }
    }

    private record Methods(Method status, Method configure, Method start, Method abort, Method disable) {
    }
}
