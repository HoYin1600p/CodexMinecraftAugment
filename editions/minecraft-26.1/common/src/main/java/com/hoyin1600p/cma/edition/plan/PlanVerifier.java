package com.hoyin1600p.cma.edition.plan;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.core.registries.BuiltInRegistries;
import com.hoyin1600p.cma.edition.client.ClientCompat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class PlanVerifier {
    /** Matches the bridge's result serialization so plan paths address the same JSON agents receive. */
    private static final Gson TREE = new GsonBuilder()
            .registerTypeAdapter(java.time.Instant.class,
                    (JsonSerializer<java.time.Instant>) (value, type, context) -> new JsonPrimitive(value.toString()))
            .create();

    private PlanVerifier() {
    }

    public static void validate(JsonObject rule) {
        if (rule == null || rule.size() == 0) return;
        String type = string(rule, "type", "action.success");
        if (!Set.of("action.success", "player.alive", "player.position", "dimension", "screen",
                "inventory.count", "crosshair.block", "variable", "result.field").contains(type)) {
            throw new IllegalArgumentException("Unknown verification type: " + type);
        }
    }

    public static Verification verify(JsonObject rule, Minecraft minecraft,
                                      Map<String, Object> outcome, Map<String, JsonElement> variables) {
        if (rule == null || rule.size() == 0) {
            return Verification.success("Action outcome accepted");
        }
        String type = string(rule, "type", "action.success");
        return switch (type) {
            case "action.success" -> Verification.success("Action succeeded");
            case "player.alive" -> booleanResult(minecraft.player != null && minecraft.player.isAlive(),
                    "player to be alive", minecraft.player == null ? "missing" : Boolean.toString(minecraft.player.isAlive()));
            case "dimension" -> {
                String expected = string(rule, "equals", "");
                String actual = minecraft.level == null ? "none" : minecraft.level.dimension().identifier().toString();
                yield booleanResult(expected.equals(actual), expected, actual);
            }
            case "screen" -> {
                String actual = ClientCompat.screen(minecraft) == null ? "none" : ClientCompat.screen(minecraft).getClass().getName();
                boolean open = bool(rule, "open", true);
                String contains = string(rule, "contains", "");
                boolean matches = open == (ClientCompat.screen(minecraft) != null) && (contains.isBlank() || actual.contains(contains));
                yield booleanResult(matches, Map.of("open", open, "contains", contains), actual);
            }
            case "player.position" -> verifyPosition(rule, minecraft);
            case "inventory.count" -> verifyInventory(rule, minecraft);
            case "crosshair.block" -> verifyCrosshair(rule, minecraft);
            case "variable" -> verifyVariable(rule, variables);
            case "result.field" -> verifyResult(rule, outcome);
            default -> Verification.failure("Unknown verification type: " + type, type, "unsupported");
        };
    }

    private static Verification verifyPosition(JsonObject rule, Minecraft minecraft) {
        if (minecraft.player == null) {
            return Verification.failure("Player is unavailable", "position", "missing");
        }
        double x = decimal(rule, "x", minecraft.player.getX());
        double y = decimal(rule, "y", minecraft.player.getY());
        double z = decimal(rule, "z", minecraft.player.getZ());
        double tolerance = decimal(rule, "tolerance", 0.75D);
        double distance = Math.sqrt(minecraft.player.distanceToSqr(x, y, z));
        return booleanResult(distance <= tolerance,
                Map.of("x", x, "y", y, "z", z, "tolerance", tolerance),
                Map.of("x", minecraft.player.getX(), "y", minecraft.player.getY(),
                        "z", minecraft.player.getZ(), "distance", distance));
    }

    private static Verification verifyInventory(JsonObject rule, Minecraft minecraft) {
        if (minecraft.player == null) {
            return Verification.failure("Player is unavailable", "inventory", "missing");
        }
        String item = string(rule, "item", "");
        int count = 0;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = minecraft.player.getInventory().getItem(slot);
            var key = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (key != null && key.toString().equals(item)) {
                count += stack.getCount();
            }
        }
        int atLeast = integer(rule, "atLeast", Integer.MIN_VALUE);
        int exact = integer(rule, "exact", Integer.MIN_VALUE);
        boolean success = exact != Integer.MIN_VALUE ? count == exact : count >= Math.max(0, atLeast);
        return booleanResult(success,
                exact != Integer.MIN_VALUE ? Map.of("item", item, "exact", exact)
                        : Map.of("item", item, "atLeast", Math.max(0, atLeast)), count);
    }

    private static Verification verifyCrosshair(JsonObject rule, Minecraft minecraft) {
        BlockPos expected = new BlockPos(integer(rule, "x", 0), integer(rule, "y", 0), integer(rule, "z", 0));
        if (!(minecraft.hitResult instanceof BlockHitResult blockHit)) {
            return Verification.failure("Crosshair is not targeting a block", expected.toShortString(), "none");
        }
        return booleanResult(expected.equals(blockHit.getBlockPos()), expected.toShortString(),
                blockHit.getBlockPos().toShortString());
    }

    private static Verification verifyVariable(JsonObject rule, Map<String, JsonElement> variables) {
        String name = string(rule, "name", "");
        JsonElement actual = variables.get(name);
        JsonElement expected = rule.get("equals");
        boolean success = actual != null && expected != null && actual.equals(expected);
        return booleanResult(success, expected == null ? "missing expected value" : expected, actual);
    }

    private static Verification verifyResult(JsonObject rule, Map<String, Object> outcome) {
        String path = string(rule, "path", "");
        Object actual = valueAt(outcome, path);
        JsonElement expected = rule.get("equals");
        String actualText = actual == null ? "null" : String.valueOf(actual);
        String expectedText = expected == null || expected.isJsonNull() ? "null"
                : expected.isJsonPrimitive() ? expected.getAsString() : expected.toString();
        return booleanResult(expectedText.equals(actualText), expectedText, actualText);
    }

    /**
     * Resolves a dotted path against action result data as agents see it over the bridge: nested maps, records
     * and other serialized objects are traversed by field name, and lists or arrays by numeric index.
     */
    static Object valueAt(Map<String, Object> root, String path) {
        Object current = root;
        for (String part : path.split("\\.")) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(part);
                continue;
            }
            JsonElement tree = current == null ? null
                    : current instanceof JsonElement element ? element : TREE.toJsonTree(current);
            if (tree instanceof JsonObject object) {
                current = object.get(part);
            } else if (tree instanceof JsonArray array && part.matches("\\d{1,6}")
                    && Integer.parseInt(part) < array.size()) {
                current = array.get(Integer.parseInt(part));
            } else {
                return null;
            }
        }
        if (current instanceof JsonNull) {
            return null;
        }
        if (current instanceof JsonPrimitive primitive) {
            return primitive.isString() ? primitive.getAsString()
                    : primitive.isBoolean() ? primitive.getAsBoolean() : primitive.getAsNumber();
        }
        return current;
    }

    private static Verification booleanResult(boolean success, Object expected, Object observed) {
        return success
                ? Verification.success("Verification passed", expected, observed)
                : Verification.failure("Verification failed", expected, observed);
    }

    private static String string(JsonObject object, String key, String fallback) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : fallback;
    }

    private static int integer(JsonObject object, String key, int fallback) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsInt() : fallback;
    }

    private static double decimal(JsonObject object, String key, double fallback) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsDouble() : fallback;
    }

    private static boolean bool(JsonObject object, String key, boolean fallback) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsBoolean() : fallback;
    }

    public record Verification(boolean success, String message, Object expected, Object observed) {
        public static Verification success(String message) {
            return new Verification(true, message, "", "");
        }

        public static Verification success(String message, Object expected, Object observed) {
            return new Verification(true, message, expected, observed);
        }

        public static Verification failure(String message, Object expected, Object observed) {
            return new Verification(false, message, expected, observed);
        }

        public Map<String, Object> data() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", success);
            result.put("message", message);
            result.put("expected", expected == null ? "" : expected);
            result.put("observed", observed == null ? "" : observed);
            return result;
        }
    }
}
