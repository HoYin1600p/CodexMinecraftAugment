package com.hoyin1600p.cma.edition.benchmark;

import com.hoyin1600p.cma.edition.EditionPlatform;
import com.hoyin1600p.cma.edition.clientsettings.ClientSettingsCompat;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Minecraft 1.21.4 adapter for the shared edition benchmark engine. */
public final class BenchmarkCompat {
    private static final String IRIS_API = "net.irisshaders.iris.api.v0.IrisApi";
    private static final String[] IRIS_CLASSES = {
            "net.irisshaders.iris.Iris",
            "net.coderbot.iris.Iris"
    };
    private static final String DH_DELAYED = "com.seibel.distanthorizons.api.DhApi$Delayed";
    private static final String[] SODIUM_CLASSES = {
            "net.caffeinemc.mods.sodium.client.SodiumClientMod",
            "me.jellysquid.mods.sodium.client.SodiumClientMod"
    };

    private static volatile Field chunkStorageField;
    private static volatile Field chunkArrayField;
    private static volatile boolean chunkStorageSearched;
    private static volatile List<Field> globalBlockEntityFields;

    private BenchmarkCompat() {
    }

    public static String dimensionId(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null) {
            return "";
        }
        return minecraft.level.dimension().location().toString();
    }

    public static String gameModeName(Minecraft minecraft) {
        if (minecraft == null || minecraft.gameMode == null || minecraft.gameMode.getPlayerMode() == null) {
            return "";
        }
        return minecraft.gameMode.getPlayerMode().getName();
    }

    public static long dayTime(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null) {
            return 0L;
        }
        return minecraft.level.getDayTime();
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
            serverLevel = server.overworld();
        }
        if (serverLevel == null) {
            return null;
        }
        return Boolean.valueOf(serverLevel.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT));
    }

    public static boolean clearWeather(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null) {
            return false;
        }
        ClientLevel level = minecraft.level;
        return !level.isRaining()
                && !level.isThundering()
                && level.getRainLevel(1.0F) <= 0.001F
                && level.getThunderLevel(1.0F) <= 0.001F;
    }

    public static int renderDistance(Minecraft minecraft) {
        if (minecraft == null || minecraft.options == null) {
            return 0;
        }
        return minecraft.options.renderDistance().get();
    }

    public static void setRenderDistance(Minecraft minecraft, int chunks) {
        if (minecraft == null || minecraft.options == null) {
            return;
        }
        minecraft.options.renderDistance().set(chunks);
        if (minecraft.level != null) {
            ClientSettingsCompat.rebuildRenderer(minecraft);
        }
    }

    public static boolean vsyncEnabled(Minecraft minecraft) {
        if (minecraft == null || minecraft.options == null) {
            return false;
        }
        return minecraft.options.enableVsync().get();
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
        if (minecraft == null || minecraft.options == null) {
            return 0;
        }
        return minecraft.options.framerateLimit().get();
    }

    public static void setFramerateLimit(Minecraft minecraft, int limit) {
        if (minecraft == null || minecraft.options == null) {
            return;
        }
        minecraft.options.framerateLimit().set(limit);
        minecraft.getFramerateLimitTracker().setFramerateLimit(minecraft.options.framerateLimit().get());
    }

    public static boolean fullscreenEnabled(Minecraft minecraft) {
        if (minecraft == null || minecraft.options == null) {
            return false;
        }
        return minecraft.options.fullscreen().get();
    }

    public static int guiScale(Minecraft minecraft) {
        if (minecraft == null || minecraft.options == null) {
            return 0;
        }
        return minecraft.options.guiScale().get();
    }

    public static boolean isWindowFocused(Minecraft minecraft) {
        return minecraft != null && minecraft.isWindowActive();
    }

    public static void moveLocalPlayer(Minecraft minecraft, double x, double y, double z, float yaw, float pitch) {
        LocalPlayer player = minecraft == null ? null : minecraft.player;
        if (player == null) {
            return;
        }
        player.setDeltaMovement(Vec3.ZERO);
        player.setPos(x, y, z);
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.setYHeadRot(yaw);
        player.yRotO = yaw;
        player.xRotO = pitch;
        player.yHeadRotO = yaw;
    }

    public static void sendCommand(Minecraft minecraft, String command) {
        if (minecraft == null || minecraft.player == null || minecraft.player.connection == null || command == null) {
            return;
        }
        String stripped = command.startsWith("/") ? command.substring(1) : command;
        if (stripped.isBlank()) {
            return;
        }
        minecraft.player.connection.sendCommand(stripped);
    }

    public static int loadedChunkCount(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null) {
            return 0;
        }
        return minecraft.level.getChunkSource().getLoadedChunksCount();
    }

    public static int entityCount(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null) {
            return 0;
        }
        return minecraft.level.getEntityCount();
    }

    public static int blockEntityCount(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null) {
            return 0;
        }
        Set<BlockEntity> unique = Collections.newSetFromMap(new IdentityHashMap<>());
        if (minecraft.levelRenderer != null) {
            collectGlobalBlockEntities(minecraft.levelRenderer, unique);
        }
        try {
            ClientChunkCache chunkSource = minecraft.level.getChunkSource();
            if (!chunkStorageSearched) {
                resolveChunkStorageFields(chunkSource.getClass());
            }
            Field storageField = chunkStorageField;
            Field arrayField = chunkArrayField;
            if (storageField != null && arrayField != null) {
                Object storage = storageField.get(chunkSource);
                if (storage != null) {
                    Object rawArray = arrayField.get(storage);
                    if (rawArray instanceof AtomicReferenceArray<?> chunks) {
                        for (int i = 0; i < chunks.length(); i++) {
                            if (chunks.get(i) instanceof LevelChunk chunk) {
                                unique.addAll(chunk.getBlockEntities().values());
                            }
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            // Safe when a mod replaces ClientChunkCache internals.
        }
        return unique.size();
    }

    public static int pendingMeshCount(Minecraft minecraft) {
        if (minecraft == null || minecraft.levelRenderer == null) {
            return -1;
        }
        try {
            SectionRenderDispatcher dispatcher = minecraft.levelRenderer.getSectionRenderDispatcher();
            return dispatcher == null ? -1 : dispatcher.getToBatchCount();
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }

    public static String biomeId(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null || minecraft.player == null) {
            return "unknown";
        }
        return minecraft.level.getBiome(minecraft.player.blockPosition()).unwrapKey()
                .map(key -> key.location().toString())
                .orElse("unknown");
    }

    public static double serverAverageTickMs(Minecraft minecraft) {
        if (minecraft == null) {
            return -1.0D;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            return -1.0D;
        }
        return server.getCurrentSmoothedTickTime();
    }

    public static String worldSeed(Minecraft minecraft) {
        if (minecraft == null) {
            return "unavailable";
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            return "unavailable";
        }
        return Long.toString(server.getWorldData().worldGenOptions().seed());
    }

    public static boolean hasOpenGlContext(Minecraft minecraft) {
        if (minecraft == null) {
            return false;
        }
        try {
            return RenderSystem.isOnRenderThread()
                    && GLFW.glfwGetCurrentContext() != 0L
                    && GL.getCapabilities() != null;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    public static String minecraftVersion() {
        return SharedConstants.getCurrentVersion().getName();
    }

    public static Map<String, Object> renderStackStatus(Minecraft minecraft) {
        Map<String, Object> shaders = shaderStatus();
        Map<String, Object> distantHorizons = distantHorizonsStatus();
        Map<String, Object> sodium = sodiumStatus();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("irisLoaded", Boolean.TRUE.equals(shaders.get("available")));
        result.put("oculusLoaded", false);
        result.put("distantHorizonsLoaded", Boolean.TRUE.equals(distantHorizons.get("available")));
        result.put("sodiumLoaded", Boolean.TRUE.equals(sodium.get("available")));
        result.put("shaders", shaders);
        result.put("distantHorizons", distantHorizons);
        result.put("sodium", sodium);
        return result;
    }

    public static List<Map<String, Object>> loadedMods(EditionPlatform platform) {
        if (platform == null) {
            return List.of();
        }
        String loader = platform.loader();
        try {
            List<Map<String, Object>> mods;
            if ("fabric".equalsIgnoreCase(loader)) {
                mods = readFabricMods();
            } else if ("neoforge".equalsIgnoreCase(loader)) {
                mods = readModListMods("net.neoforged.fml.ModList");
            } else if ("forge".equalsIgnoreCase(loader)) {
                mods = readModListMods("net.minecraftforge.fml.ModList");
            } else {
                return List.of();
            }
            mods.sort(Comparator.comparing(entry -> String.valueOf(entry.getOrDefault("id", ""))));
            return Collections.unmodifiableList(mods);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return List.of();
        }
    }

    public static boolean isModLoaded(EditionPlatform platform, String modId) {
        if (platform == null || modId == null || modId.isBlank()) {
            return false;
        }
        return platform.loadedModVersion(modId).isPresent();
    }

    public static String modVersion(EditionPlatform platform, String modId) {
        if (platform == null || modId == null || modId.isBlank()) {
            return "";
        }
        return platform.loadedModVersion(modId).orElse("");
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

    private static synchronized void resolveChunkStorageFields(Class<?> chunkCacheClass) {
        if (chunkStorageSearched) {
            return;
        }
        try {
            for (Class<?> type = chunkCacheClass; type != null; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (field.getType().getEnclosingClass() != ClientChunkCache.class) {
                        continue;
                    }
                    for (Field nested : field.getType().getDeclaredFields()) {
                        if (AtomicReferenceArray.class.isAssignableFrom(nested.getType())) {
                            field.setAccessible(true);
                            nested.setAccessible(true);
                            chunkStorageField = field;
                            chunkArrayField = nested;
                            return;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            chunkStorageField = null;
            chunkArrayField = null;
        } finally {
            chunkStorageSearched = true;
        }
    }

    private static Map<String, Object> shaderStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Object api = invokeStatic(IRIS_API, "getInstance");
            Object config = invoke(api, "getConfig");
            result.put("available", true);
            result.put("enabled", invoke(config, "areShadersEnabled"));
            result.put("inUse", invoke(api, "isShaderPackInUse"));
            result.put("pack", readIrisPackName());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            result.put("available", false);
            result.put("enabled", false);
            result.put("error", concise(exception));
        }
        return result;
    }

    private static String readIrisPackName() {
        for (String irisClass : IRIS_CLASSES) {
            try {
                Object irisConfig = invokeStatic(irisClass, "getIrisConfig");
                Object packName = invoke(irisConfig, "getShaderPackName");
                if (packName instanceof Optional<?> optional) {
                    return optional.map(Object::toString).orElse("");
                }
                return packName == null ? "" : String.valueOf(packName);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // Try alternate Iris package name.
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
            result.put("renderingEnabled", configValue(graphics, "renderingEnabled"));
            result.put("chunkRenderDistance", configValue(graphics, "chunkRenderDistance"));
            result.put("renderingMode", String.valueOf(configValue(graphics, "renderingMode")));
            result.put("lodOnlyMode", configValue(graphics, "lodOnlyMode"));
            try {
                Object threading = invoke(configs, "multiThreading");
                result.put("threadCount", configValue(threading, "threadCount"));
                result.put("threadRuntimeRatio", configValue(threading, "threadRuntimeRatio"));
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // Optional DH API 4.0+ multi-threading config group.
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
        for (String className : SODIUM_CLASSES) {
            try {
                Class.forName(className, false, BenchmarkCompat.class.getClassLoader());
                result.put("available", true);
                return result;
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Try alternate Sodium package name.
            }
        }
        result.put("available", false);
        return result;
    }

    private static List<Map<String, Object>> readFabricMods() throws ReflectiveOperationException {
        Object loader = invokeStatic("net.fabricmc.loader.api.FabricLoader", "getInstance");
        Object allMods = invoke(loader, "getAllMods");
        List<Map<String, Object>> result = new ArrayList<>();
        if (allMods instanceof Collection<?> containers) {
            for (Object container : containers) {
                Object metadata = invoke(container, "getMetadata");
                String id = String.valueOf(invoke(metadata, "getId"));
                String name = String.valueOf(invoke(metadata, "getName"));
                Object versionObj = invoke(metadata, "getVersion");
                String version = versionObj == null ? "" : String.valueOf(invoke(versionObj, "getFriendlyString"));
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", id);
                entry.put("name", name);
                entry.put("version", version);
                result.add(entry);
            }
        }
        return result;
    }

    private static List<Map<String, Object>> readModListMods(String modListClass) throws ReflectiveOperationException {
        Object modList = invokeStatic(modListClass, "get");
        Object mods = invoke(modList, "getMods");
        List<Map<String, Object>> result = new ArrayList<>();
        if (mods instanceof Collection<?> infos) {
            for (Object info : infos) {
                String id = String.valueOf(invoke(info, "getModId"));
                String name = String.valueOf(invoke(info, "getDisplayName"));
                Object versionObj = invoke(info, "getVersion");
                String version = versionObj == null ? "" : String.valueOf(versionObj);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", id);
                entry.put("name", name);
                entry.put("version", version);
                result.add(entry);
            }
        }
        return result;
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

    private static Object invoke(Object target, String methodName) throws ReflectiveOperationException {
        Method method = findPublicMethod(target.getClass(), methodName);
        return method.invoke(target);
    }

    private static Method findPublicMethod(Class<?> startType, String methodName) throws NoSuchMethodException {
        Deque<Class<?>> queue = new ArrayDeque<>();
        Set<Class<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        queue.add(startType);
        while (!queue.isEmpty()) {
            Class<?> current = queue.removeFirst();
            if (current == null || !visited.add(current)) {
                continue;
            }
            if (Modifier.isPublic(current.getModifiers())) {
                try {
                    Method method = current.getMethod(methodName);
                    if (Modifier.isPublic(method.getModifiers())
                            && Modifier.isPublic(method.getDeclaringClass().getModifiers())) {
                        return method;
                    }
                } catch (NoSuchMethodException ignored) {
                    // Continue searching public interfaces and superclasses.
                }
            }
            for (Class<?> iface : current.getInterfaces()) {
                queue.add(iface);
            }
            if (current.getSuperclass() != null) {
                queue.add(current.getSuperclass());
            }
        }
        throw new NoSuchMethodException(startType.getName() + "." + methodName + "()");
    }

    private static String concise(Throwable throwable) {
        Throwable cause = throwable.getCause() == null ? throwable : throwable.getCause();
        return cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
    }
}
