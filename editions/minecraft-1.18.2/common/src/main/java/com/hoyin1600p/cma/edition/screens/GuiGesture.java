package com.hoyin1600p.cma.edition.screens;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Bounded GUI coordinates and timing, matching the modern edition's gesture contract. */
public record GuiGesture(String kind, List<Point> points, int button, int modifiers, int ticks, long screenEpoch) {
    public record Point(double x, double y) { }

    public GuiGesture {
        if (!Set.of("hover", "click", "double_click", "drag").contains(kind)) {
            throw new IllegalArgumentException("Unknown gesture kind");
        }
        points = List.copyOf(points);
        if (points.isEmpty() || points.size() > 40 || button < 0 || button > 2 || modifiers < 0 || modifiers > 7
                || ticks < 1 || ticks > 40 || screenEpoch < 0 || (kind.equals("drag") && points.size() < 2)) {
            throw new IllegalArgumentException("Invalid bounded gesture");
        }
        for (Point point : points) {
            if (!Double.isFinite(point.x()) || !Double.isFinite(point.y()) || point.x() < 0 || point.y() < 0) {
                throw new IllegalArgumentException("Invalid GUI point");
            }
        }
        ticks = Math.max(ticks, points.size());
    }

    public static GuiGesture parse(String kind, JsonArray input, int button, int modifiers, int ticks, long epoch) {
        if (input == null || input.size() == 0 || input.size() > 40) throw new IllegalArgumentException("Invalid bounded gesture");
        List<Point> points = new ArrayList<>();
        for (JsonElement element : input) {
            if (!element.isJsonObject()) throw new IllegalArgumentException("Points require only x and y");
            JsonObject point = element.getAsJsonObject();
            if (!point.keySet().equals(Set.of("x", "y"))) throw new IllegalArgumentException("Points require only x and y");
            points.add(new Point(coordinate(point.get("x")), coordinate(point.get("y"))));
        }
        return new GuiGesture(kind, points, button, modifiers, ticks, epoch);
    }

    private static double coordinate(JsonElement value) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("Invalid GUI point");
        return value.getAsDouble();
    }

    public void requireInside(int width, int height) {
        for (Point point : points) {
            if (point.x() >= width || point.y() >= height) throw new IllegalArgumentException("Point outside GUI");
        }
    }
}
