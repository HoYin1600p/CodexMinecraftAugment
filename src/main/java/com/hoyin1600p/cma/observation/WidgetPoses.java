package com.hoyin1600p.cma.observation;

import com.mojang.math.Matrix4f;
import com.mojang.math.Vector4f;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Remembers the 2D render transform a widget was last drawn with, for screens that scale or translate their own
 * canvas with the PoseStack. Widget x/y are then canvas units, not the GUI units that clicks use. Client thread only.
 */
public final class WidgetPoses {
    private static final Map<Object, float[]> TRANSFORMS = new WeakHashMap<>();
    private static final Vector4f ORIGIN = new Vector4f();
    private static final Vector4f UNIT = new Vector4f();
    private static final float EPSILON = 1.0E-4F;

    private WidgetPoses() {
    }

    public static void record(Object widget, Matrix4f pose) {
        ORIGIN.set(0.0F, 0.0F, 0.0F, 1.0F);
        ORIGIN.transform(pose);
        UNIT.set(1.0F, 1.0F, 0.0F, 1.0F);
        UNIT.transform(pose);
        float scaleX = UNIT.x() - ORIGIN.x();
        float scaleY = UNIT.y() - ORIGIN.y();
        if (Math.abs(ORIGIN.x()) < EPSILON && Math.abs(ORIGIN.y()) < EPSILON
                && Math.abs(scaleX - 1.0F) < EPSILON && Math.abs(scaleY - 1.0F) < EPSILON) {
            if (!TRANSFORMS.isEmpty()) TRANSFORMS.remove(widget);
            return;
        }
        TRANSFORMS.put(widget, new float[]{ORIGIN.x(), ORIGIN.y(), scaleX, scaleY});
    }

    /** {offsetX, offsetY, scaleX, scaleY} mapping canvas to GUI coordinates, or null when drawn untransformed. */
    public static float[] transform(Object widget) {
        return TRANSFORMS.get(widget);
    }
}
