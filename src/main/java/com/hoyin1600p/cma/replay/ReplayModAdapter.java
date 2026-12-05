package com.hoyin1600p.cma.replay;

import net.minecraft.world.entity.Entity;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Dependency-optional adapter for ReplayMod ({@code replaymod}). ReplayMod is never a compile dependency: every class,
 * field and method below is resolved lazily, once, by an exact name from this fixed allowlist, and callers only reach
 * the fixed operations exposed here, never a generic reflection capability. A missing member leaves the adapter
 * {@code unavailable} with a reason. ReplayMod's own members keep their source names in the production jar; returned
 * vanilla objects are cast to their compiled types by callers.
 *
 * <p>Every method that touches ReplayMod state must run on the client thread.
 */
public final class ReplayModAdapter {
    static final String MOD_ID = "replaymod";

    private static final class Production {
        private static final ReplayModAdapter INSTANCE =
                new ReplayModAdapter(ReplayModAdapter::modLoaded, ReplayModAdapter.class.getClassLoader());
    }

    /** Playback state of the open replay; {@code timeMs} and {@code speed} come from ReplayMod's active sender. */
    public record Playback(int durationMs, int timeMs, boolean paused, double speed, boolean asyncMode,
                           boolean hurrying, boolean quickMode, boolean cameraView, UUID spectatedUuid,
                           int speedSliderIndex, int speedSliderSteps) {
    }

    private final BooleanSupplier modLoaded;
    private final ClassLoader loader;
    private volatile Bindings bindings;
    private volatile CastBindings castBindings;

    ReplayModAdapter(BooleanSupplier modLoaded, ClassLoader loader) {
        this.modLoaded = modLoaded;
        this.loader = loader;
    }

    public static ReplayModAdapter get() {
        return Production.INSTANCE;
    }

    private static boolean modLoaded() {
        ModList list = ModList.get();
        return list != null && list.isLoaded(MOD_ID);
    }

    /** The installed ReplayMod version string, or {@code null}. */
    public static String modVersion() {
        ModList list = ModList.get();
        if (list == null) {
            return null;
        }
        return list.getModContainerById(MOD_ID).map(container -> container.getModInfo().getVersion().toString())
                .orElse(null);
    }

    public boolean available() {
        return bindings().core != null;
    }

    public String unavailableReason() {
        return bindings().failure;
    }

    /** True when a replay is open; false when ReplayMod is missing, incompatible or idle. Never throws. */
    public boolean replayActive() {
        Core core = bindings().core;
        if (core == null) {
            return false;
        }
        try {
            return core.replayHandler() != null;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    public Path replayFolder() {
        return (Path) core().invoke(core().getReplayFolder, core().foldersService());
    }

    /**
     * Opens a replay file. Returns false when ReplayMod showed its missing-mod warning screen instead of opening it
     * (only possible with {@code checkModCompat}).
     */
    public boolean startReplay(Path file, boolean checkModCompat) {
        Core core = core();
        Object replayFile = core.invoke(core.openReplayFile, core.filesService(), file);
        Object replayModReplay = core.staticField(core.replayModReplayInstance);
        Object handler = core.invoke(core.startReplay, replayModReplay, replayFile, checkModCompat, true);
        return handler != null;
    }

    public void endReplay() {
        Core core = core();
        core.invoke(core.endReplay, core.requireReplayHandler());
    }

    public void doJump(int targetTimeMs, boolean retainCameraPosition) {
        Core core = core();
        core.invoke(core.doJump, core.requireReplayHandler(), targetTimeMs, retainCameraPosition);
    }

    public Playback playback() {
        Core core = core();
        Object handler = core.requireReplayHandler();
        Object sender = core.invoke(core.getReplaySender, handler);
        boolean hurrying = core.isHurrying.getDeclaringClass().isInstance(sender)
                && (Boolean) core.invoke(core.isHurrying, sender);
        Object slider = core.speedSlider(handler);
        return new Playback(
                (Integer) core.invoke(core.getReplayDuration, handler),
                (Integer) core.invoke(core.currentTimeStamp, sender),
                (Boolean) core.invoke(core.paused, sender),
                (Double) core.invoke(core.getReplaySpeed, sender),
                (Boolean) core.invoke(core.isAsyncMode, sender),
                hurrying,
                (Boolean) core.invoke(core.isQuickMode, handler),
                (Boolean) core.invoke(core.isCameraView, handler),
                (UUID) core.invoke(core.getSpectatedUuid, handler),
                slider == null ? -1 : (Integer) core.invoke(core.sliderGetValue, slider),
                slider == null ? -1 : (Integer) core.invoke(core.sliderGetSteps, slider));
    }

    /** Sets the overlay speed slider like a drag would; ReplayMod applies it to the sender while playing. */
    public void setSpeedSliderIndex(int index) {
        Core core = core();
        Object slider = core.speedSlider(core.requireReplayHandler());
        if (slider == null) {
            throw new IllegalStateException("the replay overlay is not available");
        }
        core.invoke(core.sliderSetValue, slider, index);
    }

    /** Resumes playback at the overlay's speed slider value, as the play button does. */
    public void play() {
        Core core = core();
        Object handler = core.requireReplayHandler();
        Object overlay = core.invoke(core.getOverlay, handler);
        if (overlay == null) {
            throw new IllegalStateException("the replay overlay is not available");
        }
        double speed = (Double) core.invoke(core.getSpeedSliderValue, overlay);
        core.invoke(core.setReplaySpeed, core.invoke(core.getReplaySender, handler), speed);
    }

    public void pause() {
        Core core = core();
        core.invoke(core.setReplaySpeed, core.invoke(core.getReplaySender, core.requireReplayHandler()), 0d);
    }

    /** Free-camera pose of the open replay: x, y, z, yaw, pitch and roll. */
    public CameraPose camera() {
        Core core = core();
        Object camera = core.requireCamera();
        Entity entity = (Entity) camera;
        return new CameraPose(entity.getX(), entity.getY(), entity.getZ(), entity.getYRot(), entity.getXRot(),
                (Float) Core.fieldValue(core.cameraRoll, camera));
    }

    public void setCamera(CameraPose pose) {
        Core core = core();
        Object camera = core.requireCamera();
        core.invoke(core.setCameraPosition, camera, pose.x(), pose.y(), pose.z());
        core.invoke(core.setCameraRotation, camera, pose.yaw(), pose.pitch(), pose.roll());
    }

    public record CameraPose(double x, double y, double z, float yaw, float pitch, float roll) {
    }

    /** The skin library: every skin with its model, or why it cannot be used. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> skins() {
        Cast cast = cast();
        return (List<Map<String, Object>>) cast.invoke(cast.listSkins, cast.skinLibrary());
    }

    public Path skinFolder() {
        Cast cast = cast();
        return (Path) cast.invoke(cast.skinFolder, null);
    }

    /** Cast members and the players in the open replay's tab list. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> castDescribe() {
        Cast cast = cast();
        return (Map<String, Object>) cast.invoke(cast.describe, cast.replayCast());
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> castSet(UUID uuid, String name, String skin, boolean nameTag) {
        Cast cast = cast();
        return (Map<String, Object>) cast.invoke(cast.set, cast.replayCast(), uuid, name, skin, nameTag);
    }

    public boolean castRemove(UUID uuid) {
        Cast cast = cast();
        return (Boolean) cast.invoke(cast.remove, cast.replayCast(), uuid);
    }

    private Cast cast() {
        core();
        CastBindings current = castBindings;
        if (current == null) {
            synchronized (this) {
                current = castBindings;
                if (current == null) {
                    current = bindCast();
                    castBindings = current;
                }
            }
        }
        if (current.cast == null) {
            throw new IllegalStateException("this ReplayMod build has no cast and skin support: " + current.failure);
        }
        return current.cast;
    }

    private CastBindings bindCast() {
        try {
            return new CastBindings(new Cast(loader), null);
        } catch (MissingMember missing) {
            return new CastBindings(null, "missing " + missing.getMessage());
        } catch (RuntimeException | LinkageError exception) {
            return new CastBindings(null, "lookup failed: " + exception.getClass().getSimpleName());
        }
    }

    private record CastBindings(Cast cast, String failure) {
    }

    /** The cast and skin library entry points of ReplayMod builds exposing ReplayCast and SkinLibrary. */
    private static final class Cast {
        private final Method replayCastGet;
        private final Method describe;
        private final Method set;
        private final Method remove;
        private final Method skinLibraryGet;
        private final Method listSkins;
        private final Method skinFolder;

        private Cast(ClassLoader loader) {
            Class<?> replayCast = Core.type(loader, "com.replaymod.replay.cast.ReplayCast");
            Class<?> skinLibrary = Core.type(loader, "com.replaymod.replay.cast.SkinLibrary");
            replayCastGet = Core.method(replayCast, "get");
            describe = Core.method(replayCast, "describe");
            set = Core.method(replayCast, "set", UUID.class, String.class, String.class, boolean.class);
            remove = Core.method(replayCast, "remove", UUID.class);
            skinLibraryGet = Core.method(skinLibrary, "get");
            listSkins = Core.method(skinLibrary, "list");
            skinFolder = Core.method(skinLibrary, "folder");
        }

        private Object replayCast() {
            return invoke(replayCastGet, null);
        }

        private Object skinLibrary() {
            return invoke(skinLibraryGet, null);
        }

        private Object invoke(Method method, Object target, Object... arguments) {
            return Core.invokeMember(method, target, arguments);
        }
    }

    private Core core() {
        Core core = bindings().core;
        if (core == null) {
            throw new IllegalStateException("ReplayMod integration unavailable: " + bindings().failure);
        }
        return core;
    }

    private Bindings bindings() {
        Bindings current = bindings;
        if (current == null) {
            synchronized (this) {
                current = bindings;
                if (current == null) {
                    current = bind();
                    bindings = current;
                }
            }
        }
        return current;
    }

    private Bindings bind() {
        boolean loaded;
        try {
            loaded = modLoaded.getAsBoolean();
        } catch (RuntimeException | LinkageError exception) {
            loaded = false;
        }
        if (!loaded) {
            return new Bindings(null, "replaymod is not installed");
        }
        try {
            return new Bindings(new Core(loader), null);
        } catch (MissingMember missing) {
            return new Bindings(null, "incompatible ReplayMod API: " + missing.getMessage());
        } catch (RuntimeException | LinkageError exception) {
            return new Bindings(null, "ReplayMod API lookup failed: " + exception.getClass().getSimpleName());
        }
    }

    private record Bindings(Core core, String failure) {
    }

    private static final class MissingMember extends RuntimeException {
        private MissingMember(String member) {
            super(member, null, false, false);
        }
    }

    private static final class Core {
        private final Field replayModInstance;
        private final Field folders;
        private final Field files;
        private final Method getReplayFolder;
        private final Method openReplayFile;
        private final Field replayModReplayInstance;
        private final Method getReplayHandler;
        private final Method startReplay;
        private final Method endReplay;
        private final Method doJump;
        private final Method getReplaySender;
        private final Method getReplayDuration;
        private final Method isQuickMode;
        private final Method isCameraView;
        private final Method getSpectatedUuid;
        private final Method getOverlay;
        private final Method currentTimeStamp;
        private final Method paused;
        private final Method getReplaySpeed;
        private final Method setReplaySpeed;
        private final Method isAsyncMode;
        private final Method isHurrying;
        private final Field speedSlider;
        private final Method getSpeedSliderValue;
        private final Method sliderGetValue;
        private final Method sliderSetValue;
        private final Method sliderGetSteps;
        private final Method getCameraEntity;
        private final Method setCameraPosition;
        private final Method setCameraRotation;
        private final Field cameraRoll;

        private Core(ClassLoader loader) {
            Class<?> replayMod = type(loader, "com.replaymod.core.ReplayMod");
            Class<?> foldersService = type(loader, "com.replaymod.core.files.ReplayFoldersService");
            Class<?> filesService = type(loader, "com.replaymod.core.files.ReplayFilesService");
            Class<?> replayFile = type(loader, "com.replaymod.replaystudio.replay.ReplayFile");
            Class<?> replayModReplay = type(loader, "com.replaymod.replay.ReplayModReplay");
            Class<?> replayHandler = type(loader, "com.replaymod.replay.ReplayHandler");
            Class<?> replaySender = type(loader, "com.replaymod.replay.ReplaySender");
            Class<?> fullReplaySender = type(loader, "com.replaymod.replay.FullReplaySender");
            Class<?> overlay = type(loader, "com.replaymod.replay.gui.overlay.GuiReplayOverlay");
            Class<?> slider = type(loader, "com.replaymod.lib.de.johni0702.minecraft.gui.element.AbstractGuiSlider");
            Class<?> cameraEntity = type(loader, "com.replaymod.replay.camera.CameraEntity");

            replayModInstance = staticField(replayMod, "instance");
            folders = field(replayMod, "folders");
            files = field(replayMod, "files");
            getReplayFolder = method(foldersService, "getReplayFolder");
            openReplayFile = method(filesService, "open", Path.class);
            replayModReplayInstance = staticField(replayModReplay, "instance");
            getReplayHandler = method(replayModReplay, "getReplayHandler");
            startReplay = method(replayModReplay, "startReplay", replayFile, boolean.class, boolean.class);
            endReplay = method(replayHandler, "endReplay");
            doJump = method(replayHandler, "doJump", int.class, boolean.class);
            getReplaySender = method(replayHandler, "getReplaySender");
            getReplayDuration = method(replayHandler, "getReplayDuration");
            isQuickMode = method(replayHandler, "isQuickMode");
            isCameraView = method(replayHandler, "isCameraView");
            getSpectatedUuid = method(replayHandler, "getSpectatedUUID");
            getOverlay = method(replayHandler, "getOverlay");
            currentTimeStamp = method(replaySender, "currentTimeStamp");
            paused = method(replaySender, "paused");
            getReplaySpeed = method(replaySender, "getReplaySpeed");
            setReplaySpeed = method(replaySender, "setReplaySpeed", double.class);
            isAsyncMode = method(replaySender, "isAsyncMode");
            isHurrying = method(fullReplaySender, "isHurrying");
            speedSlider = field(overlay, "speedSlider");
            getSpeedSliderValue = method(overlay, "getSpeedSliderValue");
            sliderGetValue = method(slider, "getValue");
            sliderSetValue = method(slider, "setValue", int.class);
            sliderGetSteps = method(slider, "getSteps");
            getCameraEntity = method(replayHandler, "getCameraEntity");
            setCameraPosition = method(cameraEntity, "setCameraPosition", double.class, double.class, double.class);
            setCameraRotation = method(cameraEntity, "setCameraRotation", float.class, float.class, float.class);
            cameraRoll = field(cameraEntity, "roll");
        }

        private Object requireCamera() {
            Object camera = invoke(getCameraEntity, requireReplayHandler());
            if (camera == null) {
                throw new IllegalStateException("the replay camera is not in the world yet");
            }
            return camera;
        }

        private Object foldersService() {
            return fieldValue(folders, staticField(replayModInstance));
        }

        private Object filesService() {
            return fieldValue(files, staticField(replayModInstance));
        }

        private Object replayHandler() {
            Object replayModReplay = fieldValue(replayModReplayInstance, null);
            return replayModReplay == null ? null : invoke(getReplayHandler, replayModReplay);
        }

        private Object requireReplayHandler() {
            Object handler = replayHandler();
            if (handler == null) {
                throw new IllegalStateException("no replay is open");
            }
            return handler;
        }

        private Object speedSlider(Object handler) {
            Object overlay = invoke(getOverlay, handler);
            return overlay == null ? null : fieldValue(speedSlider, overlay);
        }

        private Object staticField(Field field) {
            Object value = fieldValue(field, null);
            if (value == null) {
                throw new IllegalStateException("ReplayMod is not initialized (" + field.getName() + " is null)");
            }
            return value;
        }

        private static Object fieldValue(Field field, Object target) {
            try {
                return field.get(target);
            } catch (IllegalAccessException exception) {
                throw new IllegalStateException("ReplayMod field " + field.getName() + " is not accessible", exception);
            }
        }

        private Object invoke(Method method, Object target, Object... arguments) {
            return invokeMember(method, target, arguments);
        }

        private static Object invokeMember(Method method, Object target, Object... arguments) {
            try {
                return method.invoke(target, arguments);
            } catch (IllegalAccessException exception) {
                throw new IllegalStateException("ReplayMod method " + method.getName() + " is not accessible",
                        exception);
            } catch (InvocationTargetException exception) {
                Throwable cause = exception.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("ReplayMod " + method.getName() + " failed: " + cause, cause);
            }
        }

        private static Class<?> type(ClassLoader loader, String name) {
            try {
                return Class.forName(name, false, loader);
            } catch (ClassNotFoundException exception) {
                throw new MissingMember(name);
            }
        }

        private static Field staticField(Class<?> owner, String name) {
            Field field = field(owner, name);
            if (!Modifier.isStatic(field.getModifiers())) {
                throw new MissingMember(owner.getSimpleName() + "." + name + " (not static)");
            }
            return field;
        }

        private static Field field(Class<?> owner, String name) {
            try {
                return owner.getField(name);
            } catch (NoSuchFieldException exception) {
                throw new MissingMember(owner.getSimpleName() + "." + name);
            }
        }

        private static Method method(Class<?> owner, String name, Class<?>... parameters) {
            try {
                return owner.getMethod(name, parameters);
            } catch (NoSuchMethodException exception) {
                throw new MissingMember(owner.getSimpleName() + "." + name);
            }
        }
    }
}
