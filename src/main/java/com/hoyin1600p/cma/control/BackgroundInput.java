package com.hoyin1600p.cma.control;

import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import java.util.Map;
import java.util.LinkedHashMap;

/** Render/client-thread scoped input; never fabricates OS focus or sends desktop keys. */
public final class BackgroundInput {
    private static volatile ControlService service;
    private static long generation = -1, screenEpoch, frameId;
    private static Object level, screen, overlay;
    private static final ScreenEpochTracker EPOCHS = new ScreenEpochTracker();
    private static long window;
    private static double pointerX, pointerY;
    private static final ThreadLocal<Integer> synthetic = ThreadLocal.withInitial(() -> 0);
    private static volatile Map<String,Object> observation = Map.of();
    private BackgroundInput() { }
    public static void install(ControlService control) { service = control; }
    public static boolean isolated() { ControlService value=service; return value!=null && value.ownership().occupied(); }
    public static boolean active() { ControlService value=service; return value!=null && value.ownership().active(); }
    public static boolean holdsAttack() {
        ControlService value = service;
        Minecraft minecraft = Minecraft.getInstance();
        return value != null && minecraft != null && minecraft.isSameThread()
                && minecraft.options != null && value.inputs().holds(minecraft.options.keyAttack);
    }
    public static boolean onGameThread() { return service!=null && Minecraft.getInstance().isSameThread(); }
    public static boolean suppressPhysical() { return isolated() && !dispatchingSynthetic(); }
    static boolean dispatchingSynthetic() { return synthetic.get()>0; }
    public static void takeover() { if (service!=null && isolated()) service.emergencyReset(); }
    public static <T> T dispatch(java.util.function.Supplier<T> action) {
        int previous=synthetic.get(); synthetic.set(previous+1);
        try { return action.get(); } finally { synthetic.set(previous); }
    }
    public static void tick(Minecraft minecraft) {
        updateObservation(minecraft);
        if (!active()) {
            if (!isolated()) { pointerX=minecraft.mouseHandler.xpos(); pointerY=minecraft.mouseHandler.ypos(); }
            return;
        }
        long current=service.ownership().generation();
        if (generation!=current) {
            generation=current; level=minecraft.level; window=minecraft.getWindow().getWindow();
            KeyMapping.releaseAll();
            minecraft.mouseHandler.releaseMouse(); // InputConstants mixin prevents cursor warping.
        } else if (level!=minecraft.level) service.ownership().revoke("world_changed");
    }
    public static void render(Minecraft minecraft) { frameId++; }
    private static void updateObservation(Minecraft minecraft) {
        int w=minecraft.getWindow().getGuiScaledWidth(), h=minecraft.getWindow().getGuiScaledHeight();
        screen=minecraft.screen; overlay=minecraft.getOverlay();
        screenEpoch=EPOCHS.observe(screen,overlay,w,h,minecraft.getWindow().getScreenWidth(),minecraft.getWindow().getScreenHeight(),
                minecraft.getWindow().getWidth(),minecraft.getWindow().getHeight());
        Map<String,Object> value=new LinkedHashMap<>();
        value.put("screenEpoch",screenEpoch); value.put("frameId",frameId);
        value.put("screenClass",screen==null ? "none" : screen.getClass().getName());
        value.put("overlayPresent",overlay!=null);
        value.put("guiWidth",w); value.put("guiHeight",h);
        value.put("windowWidth",minecraft.getWindow().getScreenWidth()); value.put("windowHeight",minecraft.getWindow().getScreenHeight());
        value.put("renderWidth",minecraft.getWindow().getWidth()); value.put("renderHeight",minecraft.getWindow().getHeight());
        value.put("windowHandle",Long.toUnsignedString(minecraft.getWindow().getWindow()));
        if (net.minecraft.Util.getPlatform()==net.minecraft.Util.OS.WINDOWS) value.put("hwnd",Long.toUnsignedString(org.lwjgl.glfw.GLFWNativeWin32.glfwGetWin32Window(minecraft.getWindow().getWindow())));
        value.put("windowFocused",minecraft.isWindowActive()); value.put("renderAvailable",!minecraft.noRender);
        value.put("capturedAt",java.time.Instant.now().toString());
        value.put("captureNanos",System.nanoTime());
        value.put("pointerX",pointerX); value.put("pointerY",pointerY);
        observation=Map.copyOf(value);
    }
    public static Map<String,Object> observation() { return observation; }
    public static void refresh(Minecraft minecraft) { updateObservation(minecraft); }
    public static long screenEpoch() { return screenEpoch; }
    /** Game thread only: folds a screen, overlay or size change since the last tick into the epoch before reading it. */
    public static long currentScreenEpoch(Minecraft minecraft) { updateObservation(minecraft); return screenEpoch; }
    public static void cleanup(Minecraft minecraft) {
        generation=-1; level=null; window=0; KeyMapping.releaseAll(); RenderHoverLease.clear();
        // Do not grab the mouse or restore a physical key on release. Human input resumes naturally.
    }
    public static Double mouseX() { return isolated() && onGameThread() ? pointerX : null; }
    public static Double mouseY() { return isolated() && onGameThread() ? pointerY : null; }
    public static void pointer(double x, double y) { pointerX=x; pointerY=y; }
    public static boolean virtualKeyDown(long handle,int key) {
        if (key==340 || key==344) return SyntheticScreenModifiers.shiftDown();
        if (key==341 || key==345) return SyntheticScreenModifiers.controlDown();
        if (key==342 || key==346) return SyntheticScreenModifiers.altDown();
        return service!=null && service.inputs().virtualKeyDown(key);
    }
    public static boolean rawKeyDown(long handle, int key) {
        ControlService value = service;
        if (value == null || !value.inputs().rawKeyDown(key)) return false;
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.isSameThread() && minecraft.getWindow().getWindow() == handle;
    }
    public static boolean ownsWindow(long handle) { return isolated() && onGameThread() && (window==0 || window==handle); }
}
