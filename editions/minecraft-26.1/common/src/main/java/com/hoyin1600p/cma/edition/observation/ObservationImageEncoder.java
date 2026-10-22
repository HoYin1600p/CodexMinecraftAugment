package com.hoyin1600p.cma.edition.observation;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Worker-thread image conversion, independent of Minecraft and its rendering backend. */
public final class ObservationImageEncoder {
    private ObservationImageEncoder() {
    }

    public static EncodedImage encodeJpeg(int[] argb, int width, int height, int maximumWidth, float quality)
            throws IOException {
        validatePixels(argb, width, height);
        if (maximumWidth < 0 || !Float.isFinite(quality)) {
            throw new IllegalArgumentException("Invalid image width limit or JPEG quality");
        }
        BufferedImage source = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, width, height, argb, 0, width);
        BufferedImage output = source;
        if (maximumWidth > 0 && width > maximumWidth) {
            int outputHeight = Math.max(1, (int) Math.round(height * (maximumWidth / (double) width)));
            output = new BufferedImage(maximumWidth, outputHeight, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = output.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                graphics.drawImage(source, 0, 0, maximumWidth, outputHeight, null);
            } finally {
                graphics.dispose();
            }
        }
        var writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IOException("JPEG encoder is unavailable");
        }
        ImageWriter writer = writers.next();
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             MemoryCacheImageOutputStream imageOutput = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(imageOutput);
            ImageWriteParam parameters = writer.getDefaultWriteParam();
            if (parameters.canWriteCompressed()) {
                parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                parameters.setCompressionQuality(Math.max(0.1F, Math.min(1.0F, quality)));
            }
            writer.write(null, new IIOImage(output, null, null), parameters);
            imageOutput.flush();
            return new EncodedImage(bytes.toByteArray(), output.getWidth(), output.getHeight());
        } finally {
            writer.dispose();
        }
    }

    /** Forge's quantized center-region sample excludes the HUD around the edges. */
    public static String sceneSha256(int[] argb, int width, int height) {
        validatePixels(argb, width, height);
        int columns = 24;
        int rows = 14;
        byte[] sample = new byte[columns * rows * 3];
        int offset = 0;
        for (int row = 0; row < rows; row++) {
            int y = Math.min(height - 1, (int) Math.round(height * (0.15D + 0.70D * (row + 0.5D) / rows)));
            for (int column = 0; column < columns; column++) {
                int x = Math.min(width - 1, (int) Math.round(width * (0.15D + 0.70D * (column + 0.5D) / columns)));
                int pixel = argb[x + y * width];
                sample[offset++] = (byte) (((pixel >>> 16) & 0xFF) >>> 3);
                sample[offset++] = (byte) (((pixel >>> 8) & 0xFF) >>> 3);
                sample[offset++] = (byte) ((pixel & 0xFF) >>> 3);
            }
        }
        return sha256(sample);
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static void validatePixels(int[] pixels, int width, int height) {
        if (width <= 0 || height <= 0 || pixels == null || (long) width * height != pixels.length) {
            throw new IllegalArgumentException("Pixel buffer must match positive image dimensions");
        }
    }

    public record EncodedImage(byte[] bytes, int width, int height) {
        public EncodedImage {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }
}
