package com.hoyin1600p.cma.edition.benchmark;

import com.hoyin1600p.cma.edition.EditionPlatform;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Minecraft 1.19.2 benchmark adapter with the shared edition contract. */
public final class BenchmarkCompat {
    private static final String IRIS_API = "net.irisshaders.iris.api.v0.IrisApi";
    private static final String[] IRIS_CLASSES = {
            "net.coderbot.iris.Iris",
            "net.irisshaders.iris.Iris"
    };
    private static final String DH_DELAYED = "com.seibel.distanthorizons.api.DhApi$Delayed";
    private static final String[] SODIUM_CLASSES = {
            "me.jellysquid.mods.sodium.client.SodiumClientMod",
            "net.caffeinemc.mods.sodium.client.SodiumClientMod"
    };
    private static final String[] EMBEDDIUM_CLASSES = {
            "org.embeddedt.embeddium.impl.Embeddium",
            "me.jellysquid.mods.sodium.client.Embeddium"
    };
    private static final String FABRIC_LOADER = "net.fabricmc.loader.api.FabricLoader";
    private static final String[] MOD_LIST_CLASSES = {
            "net.minecraftforge.fml.ModList",
            "net.neoforged.fml.ModList"
    };

    private static volatile Field[] chunkStorageFields;
    private static volatile boolean chunkStorageResolved;
    private static volatile List<Field> globalBlockEntityFields;

    private BenchmarkCompat() {
    }

    public static String dimensionId(Minecraft minecraft) {
        return minecraft == null || minecraft.level == null ? "" : minecraft.level.dimension().location().toString();
    }

    public static String gameModeName(Minecraft minecraft) {
        return minecraft == null || minecraft.gameMode == null || minecraft.gameMode.getPlayerMode() == null
                ? "" : minecraft.gameMode.getPlayerMode().getName();
    }

    public static long dayTime(Minecraft minecraft) {
        return minecraft == null || minecraft.level == null ? 0L : minecraft.level.getDayTime();
    }

    public static Boolean daylightCycleEnabled(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null) {
            return null;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            return null;
        }
        ServerLevel serverLevel = server.getLevel(minecraft.level.dimension());
        if (serverLevel == null) {
            return null;
        }
        return Boolean.valueOf(serverLevel.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT));
    }

    public static boolean clearWeather(Minecraft minecraft) {
        return minecraft != null && minecraft.level != null
                && !minecraft.level.isRaining()
                && !minecraft.level.isThundering()
                && minecraft.level.getRainLevel(1.0F) <= 0.001F
                && minecraft.level.getThunderLevel(1.0F) <= 0.001F;
    }

    public static String biomeId(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null || minecraft.player == null) {
            return "unknown";
        }
        return minecraft.level.getBiome(minecraft.player.blockPosition()).unwrapKey()
                .map(key -> key.location().toString()).orElse("unknown");
    }

    public static double serverAverageTickMs(Minecraft minecraft) {
        if (minecraft == null || minecraft.getSingleplayerServer() == null) {
            return -1.0D;
        }
        return minecraft.getSingleplayerServer().getAverageTickTime();
    }

    public static int renderDistance(Minecraft minecraft) {
        return minecraft == null || minecraft.options == null ? 0 : minecraft.options.renderDistance().get();
    }

    public static void setRenderDistance(Minecraft minecraft, int chunks) {
        if (minecraft == null || minecraft.options == null) {
            return;
        }
        minecraft.options.renderDistance().set(chunks);
        if (minecraft.level != null && minecraft.levelRenderer != null) {
            minecraft.levelRenderer.allChanged();
        }
    }

    public static boolean vsyncEnabled(Minecraft minecraft) {
        return minecraft != null && minecraft.options != null && minecraft.options.enableVsync().get();
    }

    public static void setVsync(Minecraft minecraft, boolean enabled) {
        if (minecraft == null || minecraft.options == null) {
            return;
        }
        minecraft.options.enableVsync().set(enabled);
        if (minecraft.getWindow() != null) {
            minecraft.getWindow().updateVsync(enabled);
        }
    }

    public static int framerateLimit(Minecraft minecraft) {
        return minecraft == null || minecraft.options == null ? 0 : minecraft.options.framerateLimit().get();
    }

    public static void setFramerateLimit(Minecraft minecraft, int limit) {
        if (minecraft == null || minecraft.options == null) {
            return;
        }
        minecraft.options.framerateLimit().set(limit);
        if (minecraft.getWindow() != null) {
            minecraft.getWindow().setFramerateLimit(minecraft.options.framerateLimit().get());
        }
    }

    public static boolean fullscreenEnabled(Minecraft minecraft) {
        return minecraft != null && minecraft.options != null && minecraft.options.fullscreen().get();
    }

    public static int guiScale(Minecraft minecraft) {
        return minecraft == null || minecraft.options == null ? 0 : minecraft.options.guiScale().get();
    }

    public static String worldSeed(Minecraft minecraft) {
        if (minecraft == null || minecraft.getSingleplayerServer() == null
                || minecraft.getSingleplayerServer().getWorldData() == null) {
            return "unavailable";
        }
        return Long.toString(minecraft.getSingleplayerServer().getWorldData().worldGenSettings().seed());
    }

    public static boolean isWindowFocused(Minecraft minecraft) {
        return minecraft != null && minecraft.isWindowActive();
    }

    public static void moveLocalPlayer(Minecraft minecraft, double x, double y, double z, float yaw, float pitch) {
        if (minecraft == null || minecraft.player == null) {
            return;
        }
        minecraft.player.setPos(x, y, z);
        minecraft.player.setYRot(yaw);
        minecraft.player.setXRot(pitch);
        minecraft.player.setYHeadRot(yaw);
        minecraft.player.yRotO = yaw;
        minecraft.player.xRotO = pitch;
        minecraft.player.yHeadRotO = yaw;
    }

    public static void sendCommand(Minecraft minecraft, String command) {
        if (minecraft == null || minecraft.player == null || minecraft.player.connection == null || command == null) {
            return;
        }
        String normalized = command.startsWith("/") ? command.substring(1) : command;
        if (normalized.isBlank()) {
            return;
        }
        if (!minecraft.player.commandUnsigned(normalized)) {
            minecraft.player.commandSigned(normalized, null);
        }
    }

    public static int loadedChunkCount(Minecraft minecraft) {
        return minecraft == null || minecraft.level == null ? 0 : minecraft.level.getChunkSource().getLoadedChunksCount();
    }

    public static int entityCount(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null) {
            return 0;
        }
        int count = 0;
        for (var ignored : minecraft.level.entitiesForRendering()) {
            count++;
        }
        return count;
    }

    public static int blockEntityCount(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null) {
            return 0;
        }
        Set<BlockEntity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        collectChunkBlockEntities(minecraft.level.getChunkSource(), seen);
        if (minecraft.levelRenderer != null) {
            collectGlobalBlockEntities(minecraft.levelRenderer, seen);
        }
        return seen.size();
    }

    public static int pendingMeshCount(Minecraft minecraft) {
        if (minecraft == null || minecraft.levelRenderer == null) {
            return -1;
        }
        try {
            ChunkRenderDispatcher dispatcher = minecraft.levelRenderer.getChunkRenderDispatcher();
            return dispatcher == null ? -1 : dispatcher.getToBatchCount();
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }

    public static boolean hasOpenGlContext(Minecraft minecraft) {
        if (minecraft == null || !minecraft.isSameThread()) {
            return false;
        }
        try {
            return GLFW.glfwGetCurrentContext() != 0L && GL.getCapabilities() != null;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    public static String minecraftVersion() {
        return SharedConstants.getCurrentVersion().getName();
    }

    public static Map<String, Object> renderStackStatus(Minecraft minecraft) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("shaders", shaderStatus());
        result.put("distantHorizons", distantHorizonsStatus());
        result.put("sodium", sodiumStatus());
        return result;
    }

    public static List<Map<String, Object>> loadedMods(EditionPlatform platform) {
        List<Map<String, Object>> fabricMods = tryFabricMods();
        if (!fabricMods.isEmpty()) {
            return fabricMods;
        }
        return tryModListMods();
    }

    public static boolean isModLoaded(EditionPlatform platform, String modId) {
        return platform != null && modId != null && !modId.isBlank() && platform.loadedModVersion(modId).isPresent();
    }

    public static String modVersion(EditionPlatform platform, String modId) {
        return platform == null || modId == null || modId.isBlank() ? "" : platform.loadedModVersion(modId).orElse("");
    }

    private static void collectChunkBlockEntities(ClientChunkCache chunkCache, Set<BlockEntity> out) {
        if (chunkCache == null) {
            return;
        }
        try {
            Field[] fields = resolveChunkStorageFields();
            if (fields == null) {
                return;
            }
            Object storage = fields[0].get(chunkCache);
            if (storage == null) {
                return;
            }
            Object array = fields[1].get(storage);
            if (!(array instanceof AtomicReferenceArray<?> chunks)) {
                return;
            }
            for (int i = 0; i < chunks.length(); i++) {
                Object entry = chunks.get(i);
                if (entry instanceof LevelChunk chunk) {
                    out.addAll(chunk.getBlockEntities().values());
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Leave already-collected entries intact.
        }
    }

    private static Field[] resolveChunkStorageFields() {
        if (chunkStorageResolved) {
            return chunkStorageFields;
        }
        Field[] resolved = null;
        for (Field field : ClientChunkCache.class.getDeclaredFields()) {
            Class<?> fieldType = field.getType();
            if (fieldType.getEnclosingClass() != ClientChunkCache.class) {
                continue;
            }
            for (Field nested : fieldType.getDeclaredFields()) {
                if (AtomicReferenceArray.class.isAssignableFrom(nested.getType())) {
                    try {
                        field.setAccessible(true);
                        nested.setAccessible(true);
                        resolved = new Field[]{field, nested};
                    } catch (RuntimeException ignored) {
                        resolved = null;
                    }
                    break;
                }
            }
            if (resolved != null) {
                break;
            }
        }
        chunkStorageFields = resolved;
        chunkStorageResolved = true;
        return resolved;
    }

    private static void collectGlobalBlockEntities(LevelRenderer renderer, Set<BlockEntity> out) {
        try {
            List<Field> fields = globalBlockEntityFields;
            if (fields == null) {
                List<Field> discovered = new ArrayList<>();
                for (Field field : LevelRenderer.class.getDeclaredFields()) {
                    if (field.getType() == Set.class) {
                        try {
                            field.setAccessible(true);
                            discovered.add(field);
                        } catch (RuntimeException ignored) {
                            // Skip inaccessible fields.
                        }
                    }
                }
                fields = discovered;
                globalBlockEntityFields = fields;
            }
            for (Field field : fields) {
                Object value = field.get(renderer);
                if (!(value instanceof Set<?> set)) {
                    continue;
                }
                for (Object item : set) {
                    if (item instanceof BlockEntity entity) {
                        out.add(entity);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Leave already-collected entries intact.
        }
    }

    private static Map<String, Object> shaderStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Object api = invokeStatic(IRIS_API, "getInstance");
            Object config = invoke(api, "getConfig");
            result.put("available", true);
            result.put("enabled", Boolean.TRUE.equals(invoke(config, "areShadersEnabled")));
            result.put("inUse", Boolean.TRUE.equals(invoke(api, "isShaderPackInUse")));
            String pack = irisShaderPackName();
            if (!pack.isEmpty()) {
                result.put("pack", pack);
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            result.put("available", false);
            result.put("enabled", false);
            result.put("error", concise(exception));
        }
        return result;
    }

    private static String irisShaderPackName() {
        for (String className : IRIS_CLASSES) {
            try {
                Object irisConfig = invokeStatic(className, "getIrisConfig");
                Object packName = invoke(irisConfig, "getShaderPackName");
                if (packName instanceof Optional<?> optional) {
                    return optional.map(Object::toString).orElse("");
                }
                return packName == null ? "" : String.valueOf(packName);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // Try next known Iris class name.
            }
        }
        return "";
    }

    private static Map<String, Object> distantHorizonsStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Object configs = dhConfigs();
            Object graphics = invoke(configs, "graphics");
            result.put("available", true);
            result.put("renderingEnabled", Boolean.TRUE.equals(configValue(graphics, "renderingEnabled")));
            try {
                result.put("chunkRenderDistance", configValue(graphics, "chunkRenderDistance"));
                result.put("renderingMode", String.valueOf(configValue(graphics, "renderingMode")));
                result.put("lodOnlyMode", configValue(graphics, "lodOnlyMode"));
                Object threading = invoke(configs, "multiThreading");
                result.put("threadCount", configValue(threading, "threadCount"));
                result.put("threadRuntimeRatio", configValue(threading, "threadRuntimeRatio"));
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // Optional metadata differs across DH releases.
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            result.put("available", false);
            result.put("renderingEnabled", false);
            result.put("error", concise(exception));
        }
        return result;
    }

    private static Map<String, Object> sodiumStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        if (anyClassPresent(SODIUM_CLASSES)) {
            result.put("available", true);
            result.put("mod", "sodium");
        } else if (anyClassPresent(EMBEDDIUM_CLASSES)) {
            result.put("available", true);
            result.put("mod", "embeddium");
        } else {
            result.put("available", false);
        }
        return result;
    }

    private static List<Map<String, Object>> tryFabricMods() {
        try {
            Object loader = invokeStatic(FABRIC_LOADER, "getInstance");
            Object allMods = invoke(loader, "getAllMods");
            if (!(allMods instanceof Collection<?> containers)) {
                return List.of();
            }
            List<Map<String, Object>> mods = new ArrayList<>();
            for (Object container : containers) {
                if (container == null) {
                    continue;
                }
                Object metadata = invoke(container, "getMetadata");
                String id = String.valueOf(invoke(metadata, "getId"));
                Object versionObj = invoke(metadata, "getVersion");
                String version = versionObj == null ? "" : String.valueOf(invoke(versionObj, "getFriendlyString"));
                Object nameObj = invoke(metadata, "getName");
                String name = nameObj == null ? id : String.valueOf(nameObj);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", id);
                entry.put("version", version);
                entry.put("name", name);
                mods.add(entry);
            }
            mods.sort(Comparator.comparing(entry -> String.valueOf(entry.get("id"))));
            return List.copyOf(mods);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return List.of();
        }
    }

    private static List<Map<String, Object>> tryModListMods() {
        for (String className : MOD_LIST_CLASSES) {
            try {
                Object modList = invokeStatic(className, "get");
                Object allMods = invoke(modList, "getMods");
                if (!(allMods instanceof Collection<?> infos)) {
                    continue;
                }
                List<Map<String, Object>> mods = new ArrayList<>();
                for (Object info : infos) {
                    if (info == null) {
                        continue;
                    }
                    String id = String.valueOf(invoke(info, "getModId"));
                    Object versionObj = invoke(info, "getVersion");
                    String version = versionObj == null ? "" : String.valueOf(versionObj);
                    Object nameObj = invoke(info, "getDisplayName");
                    String name = nameObj == null ? id : String.valueOf(nameObj);
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("id", id);
                    entry.put("version", version);
                    entry.put("name", name);
                    mods.add(entry);
                }
                mods.sort(Comparator.comparing(entry -> String.valueOf(entry.get("id"))));
                return List.copyOf(mods);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // Try next loader ModList class.
            }
        }
        return List.of();
    }

    private static boolean anyClassPresent(String[] classNames) {
        ClassLoader loader = BenchmarkCompat.class.getClassLoader();
        for (String className : classNames) {
            try {
                Class.forName(className, false, loader);
                return true;
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Not loaded.
            }
        }
        return false;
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
        return findPublicMethod(type, method).invoke(null);
    }

    private static Object invoke(Object target, String method) throws ReflectiveOperationException {
        return findPublicMethod(target.getClass(), method).invoke(target);
    }

    private static Method findPublicMethod(Class<?> type, String name) throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (Modifier.isPublic(current.getModifiers())) {
                try {
                    Method method = current.getDeclaredMethod(name);
                    if (Modifier.isPublic(method.getModifiers())) {
                        return method;
                    }
                } catch (NoSuchMethodException ignored) {
                    // Continue walking.
                }
            }
            for (Class<?> iface : current.getInterfaces()) {
                Method found = findPublicInterfaceMethod(iface, name);
                if (found != null) {
                    return found;
                }
            }
        }
        throw new NoSuchMethodException(type.getName() + "." + name + "()");
    }

    private static Method findPublicInterfaceMethod(Class<?> iface, String name) {
        if (Modifier.isPublic(iface.getModifiers())) {
            try {
                Method method = iface.getDeclaredMethod(name);
                if (Modifier.isPublic(method.getModifiers())) {
                    return method;
                }
            } catch (NoSuchMethodException ignored) {
                // Check parent interfaces.
            }
        }
        for (Class<?> parent : iface.getInterfaces()) {
            Method found = findPublicInterfaceMethod(parent, name);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static String concise(Throwable throwable) {
        Throwable cause = throwable.getCause() == null ? throwable : throwable.getCause();
        return cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
    }
}
