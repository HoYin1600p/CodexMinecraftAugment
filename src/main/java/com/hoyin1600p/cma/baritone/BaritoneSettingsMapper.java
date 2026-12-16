package com.hoyin1600p.cma.baritone;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Applies unconditional Baritone safety lockdown and configured {@link BaritonePolicy} via name-based
 * settings access ({@code SettingsSink} or reflective {@code byLowerName} / field lookup), tolerating
 * optional field drift across Baritone 1.8.6 through 26.x without importing {@code baritone.*}.
 */
public final class BaritoneSettingsMapper {
    public static final List<String> LOCKDOWN_BOOLEAN_SETTINGS = List.of(
            "allowbreak",
            "allowplace",
            "allowinventory",
            "allowwaterbucketfall",
            "enterportal",
            "chatcontrol",
            "chatcontrolanyway",
            "prefixcontrol",
            "renderpath",
            "rendergoal",
            "rendergoalxzbeacon",
            "disconnectonarrival",
            "notificationonpathcomplete"
    );

    public static final List<String> LOCKDOWN_LIST_SETTINGS = List.of(
            "allowbreakanyway"
    );

    public static final Set<String> REQUIRED_SETTINGS = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            "allowbreak",
            "allowplace",
            "allowinventory",
            "allowwaterbucketfall",
            "enterportal",
            "chatcontrol",
            "chatcontrolanyway",
            "prefixcontrol",
            "allowbreakanyway"
    )));

    private BaritoneSettingsMapper() {
    }

    public interface SettingsSink {
        boolean setBoolean(String lowerName, boolean value);

        boolean clearList(String lowerName);
    }

    public record ApplyResult(
            List<String> missingSettings,
            List<String> missingRequiredSettings
    ) {
        public ApplyResult {
            missingSettings = List.copyOf(missingSettings);
            missingRequiredSettings = List.copyOf(missingRequiredSettings);
        }

        public boolean allRequiredApplied() {
            return missingRequiredSettings.isEmpty();
        }
    }

    public static boolean isRequiredSetting(String lowerName) {
        if (lowerName == null) {
            return false;
        }
        return REQUIRED_SETTINGS.contains(lowerName.toLowerCase(Locale.ROOT));
    }

    /**
     * Unconditionally forces every destructive, chat-control, render, and notification flag to {@code false}
     * and clears {@code allowBreakAnyway}. Runs even when Baritone is disabled or initialization fails.
     */
    public static ApplyResult lockdown(SettingsSink sink) {
        Objects.requireNonNull(sink, "sink");
        List<String> missing = new ArrayList<>();
        List<String> missingRequired = new ArrayList<>();
        for (String name : LOCKDOWN_BOOLEAN_SETTINGS) {
            applyBoolean(sink, name, false, missing, missingRequired);
        }
        for (String name : LOCKDOWN_LIST_SETTINGS) {
            applyClearList(sink, name, missing, missingRequired);
        }
        return new ApplyResult(missing, missingRequired);
    }

    public static ApplyResult lockdown(Object settings) {
        return lockdown(reflectSettings(settings));
    }

    /**
     * Maps {@link BaritonePolicy} onto Baritone settings while keeping {@code renderGoalXZBeacon},
     * {@code disconnectOnArrival}, and {@code notificationOnPathComplete} unconditionally {@code false}
     * and clearing {@code allowBreakAnyway} whenever {@code allowBreak} is {@code false}.
     */
    public static ApplyResult applyPolicy(BaritonePolicy policy, SettingsSink sink) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(sink, "sink");
        List<String> missing = new ArrayList<>();
        List<String> missingRequired = new ArrayList<>();

        applyBoolean(sink, "allowbreak", policy.allowBreak(), missing, missingRequired);
        applyBoolean(sink, "allowplace", policy.allowPlace(), missing, missingRequired);
        applyBoolean(sink, "allowinventory", policy.allowInventory(), missing, missingRequired);
        applyBoolean(sink, "allowwaterbucketfall", policy.allowWaterBucketFall(), missing, missingRequired);
        applyBoolean(sink, "enterportal", policy.allowPortals(), missing, missingRequired);
        applyBoolean(sink, "chatcontrol", policy.chatCommands(), missing, missingRequired);
        applyBoolean(sink, "chatcontrolanyway", policy.chatCommands(), missing, missingRequired);
        applyBoolean(sink, "prefixcontrol", policy.chatCommands(), missing, missingRequired);
        applyBoolean(sink, "renderpath", policy.renderPath(), missing, missingRequired);
        applyBoolean(sink, "rendergoal", policy.renderGoal(), missing, missingRequired);
        applyBoolean(sink, "rendergoalxzbeacon", false, missing, missingRequired);
        applyBoolean(sink, "disconnectonarrival", false, missing, missingRequired);
        applyBoolean(sink, "notificationonpathcomplete", false, missing, missingRequired);

        if (!policy.allowBreak()) {
            applyClearList(sink, "allowbreakanyway", missing, missingRequired);
        }

        return new ApplyResult(missing, missingRequired);
    }

    public static ApplyResult applyPolicy(BaritonePolicy policy, Object settings) {
        return applyPolicy(policy, reflectSettings(settings));
    }

    /**
     * Adapts any Baritone {@code Settings} instance (via its {@code byLowerName} map, with case-insensitive
     * field fallback) to a {@link SettingsSink}.
     */
    public static SettingsSink reflectSettings(Object settings) {
        Objects.requireNonNull(settings, "settings");
        Map<?, ?> byLowerName = extractByLowerName(settings);
        Map<String, Field> fieldsByLowerName = indexFieldsByLowerName(settings.getClass());
        return new ReflectiveSettingsSink(settings, byLowerName, fieldsByLowerName);
    }

    private static void applyBoolean(
            SettingsSink sink,
            String lowerName,
            boolean value,
            List<String> missing,
            List<String> missingRequired
    ) {
        if (!sink.setBoolean(lowerName, value)) {
            missing.add(lowerName);
            if (REQUIRED_SETTINGS.contains(lowerName)) {
                missingRequired.add(lowerName);
            }
        }
    }

    private static void applyClearList(
            SettingsSink sink,
            String lowerName,
            List<String> missing,
            List<String> missingRequired
    ) {
        if (!sink.clearList(lowerName)) {
            missing.add(lowerName);
            if (REQUIRED_SETTINGS.contains(lowerName)) {
                missingRequired.add(lowerName);
            }
        }
    }

    private static Map<?, ?> extractByLowerName(Object settings) {
        Field field = findField(settings.getClass(), "byLowerName");
        if (field == null) {
            return null;
        }
        try {
            Object raw = field.get(settings);
            return raw instanceof Map<?, ?> map ? map : null;
        } catch (IllegalAccessException ignored) {
            return null;
        }
    }

    private static Map<String, Field> indexFieldsByLowerName(Class<?> type) {
        Map<String, Field> result = new HashMap<>();
        for (Field field : type.getFields()) {
            if (ensureAccessible(field)) {
                result.putIfAbsent(field.getName().toLowerCase(Locale.ROOT), field);
            }
        }
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                String key = field.getName().toLowerCase(Locale.ROOT);
                if (!result.containsKey(key) && ensureAccessible(field)) {
                    result.put(key, field);
                }
            }
        }
        return result;
    }

    private static Field findField(Class<?> type, String name) {
        try {
            Field field = type.getField(name);
            return ensureAccessible(field) ? field : null;
        } catch (NoSuchFieldException ignored) {
            for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
                try {
                    Field declared = current.getDeclaredField(name);
                    return ensureAccessible(declared) ? declared : null;
                } catch (NoSuchFieldException ignoredNested) {
                    // Continue walking superclasses.
                }
            }
            return null;
        }
    }

    private static boolean ensureAccessible(Field field) {
        if (Modifier.isPublic(field.getModifiers())
                && Modifier.isPublic(field.getDeclaringClass().getModifiers())) {
            return true;
        }
        return field.trySetAccessible();
    }

    private static final class ReflectiveSettingsSink implements SettingsSink {
        private final Object settings;
        private final Map<?, ?> byLowerName;
        private final Map<String, Field> fieldsByLowerName;

        private ReflectiveSettingsSink(
                Object settings,
                Map<?, ?> byLowerName,
                Map<String, Field> fieldsByLowerName
        ) {
            this.settings = settings;
            this.byLowerName = byLowerName;
            this.fieldsByLowerName = fieldsByLowerName;
        }

        @Override
        public boolean setBoolean(String lowerName, boolean value) {
            String key = lowerName.toLowerCase(Locale.ROOT);
            Object holder = resolveSettingHolder(key);
            if (holder == null) {
                return false;
            }
            Field valueField = findField(holder.getClass(), "value");
            if (valueField == null) {
                return false;
            }
            try {
                Class<?> fieldType = valueField.getType();
                if (fieldType == boolean.class) {
                    valueField.setBoolean(holder, value);
                    return true;
                }
                Object current = valueField.get(holder);
                if (fieldType == Boolean.class
                        || (fieldType == Object.class && (current == null || current instanceof Boolean))) {
                    valueField.set(holder, Boolean.valueOf(value));
                    return true;
                }
                return false;
            } catch (IllegalAccessException | IllegalArgumentException ignored) {
                return false;
            }
        }

        @Override
        public boolean clearList(String lowerName) {
            String key = lowerName.toLowerCase(Locale.ROOT);
            Object holder = resolveSettingHolder(key);
            if (holder == null) {
                return false;
            }
            if (holder instanceof Collection<?> directCollection) {
                return clearCollection(directCollection);
            }
            Field valueField = findField(holder.getClass(), "value");
            if (valueField == null) {
                return false;
            }
            try {
                Object current = valueField.get(holder);
                if (current instanceof Collection<?> collection) {
                    if (clearCollection(collection)) {
                        return true;
                    }
                    valueField.set(holder, new ArrayList<>());
                    return true;
                }
                if (current == null && Collection.class.isAssignableFrom(valueField.getType())) {
                    valueField.set(holder, new ArrayList<>());
                    return true;
                }
                return false;
            } catch (IllegalAccessException | IllegalArgumentException ignored) {
                return false;
            }
        }

        private Object resolveSettingHolder(String lowerName) {
            if (byLowerName != null) {
                Object fromMap = byLowerName.get(lowerName);
                if (fromMap != null) {
                    return fromMap;
                }
            }
            Field field = fieldsByLowerName.get(lowerName);
            if (field == null) {
                return null;
            }
            try {
                return field.get(settings);
            } catch (IllegalAccessException ignored) {
                return null;
            }
        }

        private static boolean clearCollection(Collection<?> collection) {
            try {
                collection.clear();
                return true;
            } catch (UnsupportedOperationException ignored) {
                return false;
            }
        }
    }
}
