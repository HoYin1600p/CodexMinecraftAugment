package com.hoyin1600p.cma.edition.benchmark;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.hoyin1600p.cma.edition.runtime.EditionRuntimePaths;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** A deterministic spectator-flight route owned by CMA (edition-shared parity with root {@code BenchmarkRoute}). */
public final class EditionBenchmarkRoute {
    private static final Gson GSON = new Gson();
    private static final int MAX_ROUTE_BYTES = 1_048_576;

    public String name = "generated-flight";
    public List<RoutePoint> points = new ArrayList<>();

    public static Loaded generated(Minecraft minecraft) {
        return generated(minecraft, "mixed-worst-case");
    }

    public static Loaded generated(Minecraft minecraft, String requestedProfile) {
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            throw new IllegalStateException("A benchmark route requires a loaded client world");
        }
        return generated(
                BenchmarkCompat.dimensionId(minecraft),
                minecraft.player.getX(),
                minecraft.player.getY(),
                minecraft.player.getZ(),
                minecraft.player.getYRot(),
                minecraft.player.getXRot(),
                requestedProfile
        );
    }

    public static Loaded generated(
            String dimension, double x, double y, double z, float yaw, float pitch, String requestedProfile
    ) {
        String resolvedDimension = dimension == null || dimension.isBlank() ? "minecraft:overworld" : dimension;
        RoutePoint start = new RoutePoint("start", resolvedDimension, x, y, z, yaw, pitch);
        EditionBenchmarkRoute route = new EditionBenchmarkRoute();
        String profile = requestedProfile == null || requestedProfile.isBlank()
                ? "mixed-worst-case" : requestedProfile.trim();
        route.name = profile;
        start.segment = "setup";
        start.phase = "setup";
        route.points.add(start);

        double yawRadians = Math.toRadians(start.yaw);
        double forwardX = -Math.sin(yawRadians);
        double forwardZ = Math.cos(yawRadians);
        double rightX = Math.cos(yawRadians);
        double rightZ = Math.sin(yawRadians);
        switch (profile) {
            case "render-sweep" -> route.renderSweep(start);
            case "warm-streaming" -> route.streaming(start, forwardX, forwardZ, rightX, rightZ, false);
            case "cold-generation" -> route.streaming(start, forwardX, forwardZ, rightX, rightZ, true);
            case "boundary-churn" -> route.boundaryChurn(start);
            case "create-simulation" -> route.createSimulation(start);
            case "mixed-worst-case", "flight", "diagnose", "compare", "compare-exact" ->
                    route.mixed(start, forwardX, forwardZ, rightX, rightZ);
            case "route" -> throw new IllegalArgumentException("route mode requires an explicit routeFile");
            default -> throw new IllegalArgumentException("Unknown generated benchmark profile: " + profile);
        }
        validate(route);
        String json = GSON.toJson(route);
        return new Loaded(route, "generated-" + profile, sha256(json.getBytes(StandardCharsets.UTF_8)));
    }

    public static Loaded load(EditionRuntimePaths paths, String requestedFile) throws IOException {
        if (paths == null) {
            throw new IllegalStateException("Edition runtime paths are not initialized");
        }
        List<Path> roots = List.of(
                paths.runtimeDirectory().resolve("routes"),
                paths.configDirectory().resolve("routes")
        );
        return load(roots, requestedFile);
    }

    public static Loaded load(List<Path> candidateRoots, String requestedFile) throws IOException {
        if (requestedFile == null || !requestedFile.matches("[A-Za-z0-9._-]{1,128}")
                || requestedFile.contains("..") || requestedFile.equals(".")) {
            throw new IllegalArgumentException("Route file must be a simple 1-128 character filename without path traversal");
        }
        if (candidateRoots == null || candidateRoots.isEmpty()) {
            throw new IOException("No benchmark route directories are configured");
        }
        for (Path candidateRoot : candidateRoots) {
            if (candidateRoot == null) {
                continue;
            }
            Path root = candidateRoot.toAbsolutePath().normalize();
            Path path = root.resolve(requestedFile).toAbsolutePath().normalize();
            if (!path.startsWith(root)) {
                throw new IllegalArgumentException("Route file escapes route directory: " + requestedFile);
            }
            if (!Files.isRegularFile(path)) {
                continue;
            }
            Path realRoot = root.toRealPath();
            Path realPath = path.toRealPath();
            if (!realPath.startsWith(realRoot)) {
                throw new IllegalArgumentException("Route file symlink escapes route directory: " + requestedFile);
            }
            if (Files.size(realPath) > MAX_ROUTE_BYTES) {
                throw new IOException("Benchmark route exceeds the 1 MiB limit");
            }
            byte[] bytes;
            try (InputStream input = Files.newInputStream(realPath)) {
                bytes = input.readNBytes(MAX_ROUTE_BYTES + 1);
            }
            if (bytes.length > MAX_ROUTE_BYTES) {
                throw new IOException("Benchmark route exceeds the 1 MiB limit");
            }
            try {
                EditionBenchmarkRoute route = GSON.fromJson(
                        new String(bytes, StandardCharsets.UTF_8), EditionBenchmarkRoute.class);
                validate(route);
                return new Loaded(route, path.toString(), sha256(bytes));
            } catch (JsonParseException exception) {
                throw new IOException("Invalid benchmark route JSON: " + exception.getMessage(), exception);
            }
        }
        throw new IOException("Benchmark route '" + requestedFile + "' was not found in " + candidateRoots);
    }

    static void validate(EditionBenchmarkRoute route) {
        if (route == null || route.points == null || route.points.size() < 2 || route.points.size() > 256) {
            throw new IllegalArgumentException("A benchmark route requires 2-256 points");
        }
        for (RoutePoint point : route.points) {
            if (point == null || point.dimension == null || point.dimension.isBlank()
                    || !Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)
                    || !Float.isFinite(point.yaw) || !Float.isFinite(point.pitch)
                    || point.holdTicks < 0 || point.holdTicks > 72000
                    || !safeToken(point.label, 128) || !safeToken(point.segment, 128)
                    || !safeToken(point.phase, 128)) {
                throw new IllegalArgumentException("Benchmark route contains an invalid point");
            }
        }
    }

    private static boolean safeToken(String value, int maximumLength) {
        return value != null && value.length() <= maximumLength
                && value.chars().allMatch(character -> character >= 32 && character != 127);
    }

    private void addRelative(
            RoutePoint start, String label,
            double forwardX, double forwardZ, double rightX, double rightZ,
            double forward, double right, double up, float yawOffset, float pitch
    ) {
        RoutePoint point = new RoutePoint(
                label, start.dimension,
                start.x + forwardX * forward + rightX * right,
                start.y + up,
                start.z + forwardZ * forward + rightZ * right,
                start.yaw + yawOffset,
                pitch
        );
        point.segment = label;
        point.phase = "flight";
        points.add(point);
    }

    private void mixed(RoutePoint start, double forwardX, double forwardZ, double rightX, double rightZ) {
        addRelative(start, "factory-near", forwardX, forwardZ, rightX, rightZ, 56.0D, 0.0D, 8.0D, 0.0F, -8.0F);
        addRelative(start, "factory-high", forwardX, forwardZ, rightX, rightZ, 64.0D, 36.0D, 18.0D, 55.0F, -12.0F);
        addRelative(start, "chunk-crossing", forwardX, forwardZ, rightX, rightZ, 128.0D, 64.0D, 12.0D, 100.0F, 4.0F);
        addRelative(start, "entity-particle-pass", forwardX, forwardZ, rightX, rightZ, 18.0D, 46.0D, 6.0D, 145.0F, 6.0F);
        addRelative(start, "horizon-return", forwardX, forwardZ, rightX, rightZ, -96.0D, -72.0D, 26.0D, 225.0F, -10.0F);
        addRelative(start, "translucent-sweep", forwardX, forwardZ, rightX, rightZ, -12.0D, -58.0D, 9.0D, 285.0F, 4.0F);
        addRelative(start, "return", forwardX, forwardZ, rightX, rightZ, 0.0D, 0.0D, 0.0D, 0.0F, start.pitch);
    }

    private void renderSweep(RoutePoint start) {
        orbit(start, "near-orbit", 24.0D, 6.0D, 8, 0.0D);
        RoutePoint snapLeft = copyAt(start, "near-camera-left", start.x + 24.0D, start.y + 6.0D, start.z, start.yaw - 90.0F, 0.0F);
        snapLeft.phase = "camera-turn";
        snapLeft.holdTicks = 20;
        points.add(snapLeft);
        RoutePoint snapRight = copyAt(start, "near-camera-right", snapLeft.x, snapLeft.y, snapLeft.z, start.yaw + 90.0F, 0.0F);
        snapRight.phase = "camera-turn";
        snapRight.holdTicks = 20;
        points.add(snapRight);
        orbit(start, "medium-orbit", 56.0D, 18.0D, 12, 18.0D);
        orbit(start, "horizon-orbit", 112.0D, 34.0D, 16, 8.0D);
        points.add(copyAt(start, "render-return", start.x, start.y, start.z, start.yaw, start.pitch));
    }

    private void streaming(
            RoutePoint start, double forwardX, double forwardZ, double rightX, double rightZ, boolean cold
    ) {
        int pointsCount = cold ? 12 : 8;
        double stride = cold ? 160.0D : 128.0D;
        for (int index = 1; index <= pointsCount; index++) {
            double side = (index % 2 == 0 ? 1.0D : -1.0D) * 48.0D;
            addRelative(start, (cold ? "cold-generation-" : "warm-stream-") + index,
                    forwardX, forwardZ, rightX, rightZ, stride * index, side, 28.0D,
                    index % 2 == 0 ? 18.0F : -18.0F, -8.0F);
            RoutePoint point = points.get(points.size() - 1);
            point.phase = cold ? "cold-generation" : "warm-streaming";
            point.segment = cold ? "cold-" + index : "warm-" + index;
        }
        if (!cold) {
            points.add(copyAt(start, "stream-return", start.x, start.y, start.z, start.yaw, start.pitch));
        }
    }

    private void boundaryChurn(RoutePoint start) {
        int count = 32;
        double radius = 112.0D;
        for (int index = 0; index < count; index++) {
            double angle = Math.PI * 2.0D * index / count;
            double x = radius * Math.sin(angle);
            double z = radius * Math.sin(angle) * Math.cos(angle);
            RoutePoint point = copyAt(start, "boundary-" + (index + 1), start.x + x, start.y + 20.0D,
                    start.z + z, (float) Math.toDegrees(Math.atan2(-x, z)), -6.0F);
            point.segment = index < count / 2 ? "boundary-loop-a" : "boundary-loop-b";
            point.phase = "chunk-boundary-churn";
            points.add(point);
        }
        points.add(copyAt(start, "boundary-return", start.x, start.y, start.z, start.yaw, start.pitch));
    }

    private void createSimulation(RoutePoint start) {
        RoutePoint stationary = copyAt(start, "create-stationary", start.x, start.y + 8.0D, start.z, start.yaw, -4.0F);
        stationary.phase = "stationary-simulation";
        stationary.holdTicks = 240;
        points.add(stationary);
        orbit(start, "create-near-orbit", 32.0D, 10.0D, 16, 0.0D);
        orbit(start, "create-high-orbit", 64.0D, 24.0D, 16, 12.0D);
        points.add(copyAt(start, "create-return", start.x, start.y, start.z, start.yaw, start.pitch));
    }

    private void orbit(RoutePoint start, String segment, double radius, double height, int count, double angleOffset) {
        for (int index = 0; index < count; index++) {
            double angle = Math.toRadians(angleOffset) + Math.PI * 2.0D * index / count;
            double x = start.x + Math.cos(angle) * radius;
            double z = start.z + Math.sin(angle) * radius;
            float yaw = (float) Math.toDegrees(Math.atan2(start.z - z, start.x - x)) - 90.0F;
            RoutePoint point = copyAt(start, segment + "-" + (index + 1), x, start.y + height, z, yaw, -8.0F);
            point.segment = segment;
            point.phase = "render-orbit";
            points.add(point);
        }
    }

    private static RoutePoint copyAt(
            RoutePoint start, String label, double x, double y, double z, float yaw, float pitch
    ) {
        RoutePoint point = new RoutePoint(label, start.dimension, x, y, z, yaw, pitch);
        point.segment = label;
        point.phase = "flight";
        return point;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public record Loaded(EditionBenchmarkRoute route, String source, String hashSha256) {
    }

    public static final class RoutePoint {
        public String label = "";
        public String dimension = "minecraft:overworld";
        public double x;
        public double y = 80.0D;
        public double z;
        public float yaw;
        public float pitch;
        public String segment = "";
        public String phase = "flight";
        public int holdTicks;

        public RoutePoint() {
        }

        RoutePoint(String label, String dimension, double x, double y, double z, float yaw, float pitch) {
            this.label = label;
            this.dimension = dimension;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }
}
