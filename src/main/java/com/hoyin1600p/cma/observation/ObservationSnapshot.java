package com.hoyin1600p.cma.observation;

import com.hoyin1600p.cma.inventory.InventorySnapshot;

import java.util.List;
import java.util.Map;

public record ObservationSnapshot(
        int schemaVersion,
        long frameId,
        String capturedAt,
        long monotonicNanos,
        List<String> reasons,
        Viewport viewport,
        Mouse mouse,
        ScreenInfo screen,
        PlayerInfo player,
        Map<String, Object> crosshair,
        InventorySnapshot inventory,
        List<WidgetInfo> widgets,
        ImageInfo image,
        CaptureMetrics metrics
) {
    public ObservationSnapshot withImageFilename(String filename) {
        return new ObservationSnapshot(
                schemaVersion,
                frameId,
                capturedAt,
                monotonicNanos,
                reasons,
                viewport,
                mouse,
                screen,
                player,
                crosshair,
                inventory,
                widgets,
                new ImageInfo(
                        filename,
                        image.sha256(),
                        image.sceneSha256(),
                        image.bytes(),
                        image.width(),
                        image.height(),
                        image.format()
                ),
                metrics
        );
    }

    public record Viewport(
            int framebufferWidth,
            int framebufferHeight,
            int guiWidth,
            int guiHeight,
            double guiScale
    ) {
    }

    public record Mouse(
            double windowX,
            double windowY,
            double framebufferX,
            double framebufferY,
            double guiX,
            double guiY,
            boolean grabbed
    ) {
    }

    public record ScreenInfo(String className, String title, int width, int height, boolean pauseScreen) {
    }

    public record PlayerInfo(
            boolean present,
            String dimension,
            String gameMode,
            double x,
            double y,
            double z,
            float yaw,
            float pitch
    ) {
    }

    public record WidgetInfo(
            String id,
            String path,
            String className,
            String type,
            String text,
            Integer x,
            Integer y,
            Integer width,
            Integer height,
            boolean visible,
            boolean active,
            boolean focused,
            boolean hovered,
            boolean actionable,
            Map<String, Object> attributes
    ) {
    }

    public record ImageInfo(
            String filename,
            String sha256,
            String sceneSha256,
            long bytes,
            int width,
            int height,
            String format
    ) {
    }

    public record CaptureMetrics(
            double inspectionMilliseconds,
            double framebufferReadbackMilliseconds,
            double pixelConversionMilliseconds,
            double imageEncodeMilliseconds,
            double imageWriteMilliseconds,
            double elapsedBeforeManifestMilliseconds
    ) {
    }
}
