package com.hoyin1600p.cma.control;

import com.google.gson.*;
import java.util.*;

/** Pure validation shared by runtime admission and contract tests. Coordinates are GUI units. */
public record GuiGesture(String kind, List<Point> points, int button, int modifiers, int ticks, long screenEpoch) {
    public record Point(double x, double y) { }
    public static GuiGesture parse(JsonObject value) {
        Set<String> fields = Set.of("kind", "points", "button", "modifiers", "ticks", "screenEpoch");
        if (!fields.containsAll(value.keySet())) throw new IllegalArgumentException("Unknown gesture argument");
        String kind = value.get("kind").getAsString();
        if (!Set.of("hover", "click", "double_click", "drag").contains(kind)) throw new IllegalArgumentException("Unknown gesture kind");
        int button = value.has("button") ? value.get("button").getAsInt() : 0;
        int modifiers = value.has("modifiers") ? value.get("modifiers").getAsInt() : 0;
        int ticks = value.has("ticks") ? value.get("ticks").getAsInt() : 2;
        long epoch = value.get("screenEpoch").getAsLong();
        JsonArray input = value.getAsJsonArray("points");
        if (input == null || input.size() < 1 || input.size() > 40 || button < 0 || button > 2 || modifiers < 0 || modifiers > 7
                || ticks < 1 || ticks > 40 || epoch < 0 || (kind.equals("drag") && input.size() < 2)) throw new IllegalArgumentException("Invalid bounded gesture");
        List<Point> points = new ArrayList<>();
        for (JsonElement element : input) {
            JsonObject point = element.getAsJsonObject();
            if (!point.keySet().equals(Set.of("x", "y"))) throw new IllegalArgumentException("Points require only x and y");
            double x = point.get("x").getAsDouble(), y = point.get("y").getAsDouble();
            if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || y < 0) throw new IllegalArgumentException("Invalid GUI point");
            points.add(new Point(x,y));
        }
        return new GuiGesture(kind,List.copyOf(points),button,modifiers,Math.max(ticks,points.size()),epoch);
    }
}
