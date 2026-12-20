package com.hoyin1600p.cma.control;

import com.google.gson.JsonObject;
import com.hoyin1600p.cma.api.*;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import java.util.*;

/** Bounded input dispatched inside Minecraft; no OS input or host clipboard APIs. */
public final class BackgroundActions {
    private BackgroundActions() { }
    public static ControlAction pulse(JsonObject arguments) {
        int ticks = arguments.has("ticks") ? arguments.get("ticks").getAsInt() : 1;
        if (ticks < 1 || ticks > 40) throw new IllegalArgumentException("Pulse must be 1..40 ticks");
        List<String> keys = new ArrayList<>();
        for (var key : arguments.getAsJsonArray("keys")) keys.add(key.getAsString());
        if (keys.isEmpty() || keys.size() > 16) throw new IllegalArgumentException("Pulse requires 1..16 logical keys");
        return new ControlAction() {
            public String type() { return "input.pulse"; }
            public String describe() { return "Bounded logical input pulse"; }
            public ActionExecution start(ControlContext context) {
                List<KeyMapping> mappings=keys.stream().map(k -> context.inputs().find(k).orElseThrow(() -> new IllegalArgumentException("Unknown logical key: "+k))).toList();
                return new ActionExecution() {
                    int elapsed; final long deadline=System.nanoTime()+2_000_000_000L;
                    public ActionOutcome tick(ControlContext ctx) {
                        if (elapsed++ == 0) mappings.forEach(k -> ctx.inputs().set(k,true));
                        if (elapsed < ticks && System.nanoTime() < deadline) return null;
                        cancel(ctx); return ActionOutcome.success("Input released after bounded pulse",Map.of("dispatch","completed","verification","inspect state.full for task postcondition","ticks",elapsed));
                    }
                    public void cancel(ControlContext ctx) { mappings.forEach(k -> ctx.inputs().set(k,false)); }
                };
            }
        };
    }
    public static ControlAction replaceText(String text, long epoch) {
        return replaceText(text, epoch, null, null);
    }
    public static ControlAction replaceText(String text, long epoch, Integer x, Integer y) {
        if (text.length()>4096) throw new IllegalArgumentException("Text exceeds 4096 characters");
        if ((x==null) != (y==null)) throw new IllegalArgumentException("Specify both x and y to focus an EditBox, or neither");
        return new ControlAction() {
            public String type() { return "ui.replace_text"; }
            public String describe() { return x==null ? "Replace the focused EditBox without clipboard access" : "Focus the EditBox at a GUI point and replace its text"; }
            public ActionExecution start(ControlContext ctx) {
                ScreenEpochTracker.requireCurrent(epoch,BackgroundInput.currentScreenEpoch(ctx.minecraft()));
                if (ctx.minecraft().screen==null) throw new IllegalStateException("No screen is open");
                if (x!=null) focusEditBoxAt(ctx.minecraft().screen, x, y);
                if (!(ctx.minecraft().screen.getFocused() instanceof EditBox box) || !((com.hoyin1600p.cma.mixin.EditBoxAccessor)box).cma$isEditable() || !box.isVisible()) throw new IllegalStateException("Focused widget is not an editable visible EditBox; use a typed adapter");
                box.setValue(text);
                boolean secret=com.hoyin1600p.cma.observation.SecretTextFields.isSecret(box);
                return tick -> ActionOutcome.success("Focused text replaced",Map.of("dispatch","completed","verified",box.getValue().equals(text),"actualText",secret?com.hoyin1600p.cma.observation.SecretTextFields.REDACTED:box.getValue(),"redacted",secret));
            }
        };
    }
    private static void focusEditBoxAt(Screen screen, int x, int y) {
        EditBox target=screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .filter(box -> box.isVisible() && box.isMouseOver(x,y)).findFirst()
                .orElseThrow(() -> new IllegalStateException("No visible EditBox at GUI point "+x+","+y));
        for (var child:screen.children()) if (child instanceof EditBox other && other!=target) other.setFocus(false);
        screen.setFocused(target);
        target.setFocus(true);
    }
    public static ControlAction gesture(GuiGesture spec) {
        return new ControlAction() {
            public String type() { return "ui.gesture"; }
            public String describe() { return "Bounded "+spec.kind()+" GUI gesture"; }
            public ActionExecution start(ControlContext ctx) {
                ScreenEpochTracker.requireCurrent(spec.screenEpoch(),BackgroundInput.currentScreenEpoch(ctx.minecraft()));
                if (ctx.minecraft().screen==null) throw new IllegalStateException("No screen is open");
                Screen screen=ctx.minecraft().screen;
                for (var p:spec.points()) if (p.x()>=screen.width || p.y()>=screen.height) throw new IllegalArgumentException("Point outside GUI");
                return new ActionExecution() {
                    final long deadline=System.nanoTime()+2_000_000_000L;
                    final int width=screen.width,height=screen.height;
                    int elapsed; boolean down; RenderHoverLease hover;
                    GuiGesture.Point last=spec.points().get(0);
                    boolean valid() { return ctx.minecraft().getOverlay()==null && ctx.minecraft().screen==screen && width==screen.width && height==screen.height && BackgroundInput.screenEpoch()==spec.screenEpoch() && System.nanoTime()<deadline; }
                    public ActionOutcome tick(ControlContext tick) {
                        if (!valid()) { cancel(tick); return ActionOutcome.failure("Gesture target changed or deadline expired"); }
                        var point=spec.points().get(Math.min(spec.points().size()-1,elapsed));
                        if (hover!=null) hover.close();
                        double wx=point.x()*ctx.minecraft().getWindow().getScreenWidth()/width;
                        double wy=point.y()*ctx.minecraft().getWindow().getScreenHeight()/height;
                        BackgroundInput.pointer(wx,wy);
                        hover=RenderHoverLease.acquire(spec.modifiers(),wx,wy,this::valid);
                        SyntheticScreenModifiers.withModifiers(spec.modifiers(), () -> {
                            screen.mouseMoved(point.x(),point.y());
                            if (elapsed==0 && !spec.kind().equals("hover")) {
                                down=true; ScreenInputDispatcher.click(screen,point.x(),point.y(),spec.button(),true);
                            } else if (down && spec.kind().equals("drag")) {
                                ScreenInputDispatcher.drag(screen,point.x(),point.y(),spec.button(),point.x()-last.x(),point.y()-last.y());
                            }
                            return true;
                        });
                        last=point;
                        if (++elapsed<spec.ticks() && ctx.minecraft().screen==screen) return null;
                        cancel(tick);
                        if (spec.kind().equals("double_click") && ctx.minecraft().screen==screen) SyntheticScreenModifiers.withModifiers(spec.modifiers(), () -> {
                            try { ScreenInputDispatcher.click(screen,point.x(),point.y(),spec.button(),true); }
                            finally { Screen release=ctx.minecraft().screen; if(release!=null) ScreenInputDispatcher.click(release,point.x(),point.y(),spec.button(),false); }
                            return true;
                        });
                        return ActionOutcome.success("Gesture dispatched and input released",Map.of("dispatch","completed","verification","required","screenChanged",ctx.minecraft().screen!=screen));
                    }
                    public void cancel(ControlContext tick) {
                        try { if(down) { down=false; Screen target=ctx.minecraft().screen; if(target!=null) SyntheticScreenModifiers.withModifiers(spec.modifiers(), () -> ScreenInputDispatcher.click(target,last.x(),last.y(),spec.button(),false)); } }
                        finally { if(hover!=null) {hover.close();hover=null;} }
                    }
                };
            }
        };
    }
}
