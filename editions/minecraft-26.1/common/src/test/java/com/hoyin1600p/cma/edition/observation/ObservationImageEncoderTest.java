package com.hoyin1600p.cma.edition.observation;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObservationImageEncoderTest {
    @Test
    void writesDecodableJpegAndScalesItsAspectRatio() throws Exception {
        int[] pixels = new int[16 * 8];
        Arrays.fill(pixels, 0xFFFF0000);
        var encoded = ObservationImageEncoder.encodeJpeg(pixels, 16, 8, 8, 0.84F);
        var decoded = ImageIO.read(new ByteArrayInputStream(encoded.bytes()));
        assertEquals(8, encoded.width());
        assertEquals(4, encoded.height());
        assertEquals(encoded.width(), decoded.getWidth());
        assertEquals(encoded.height(), decoded.getHeight());
        int color = decoded.getRGB(4, 2);
        assertTrue((color >>> 16 & 255) > 240);
        assertTrue((color >>> 8 & 255) < 10);
        assertTrue((color & 255) < 10);
    }

    @Test
    void sceneHashIgnoresHudEdgesAlphaAndSmallColorNoise() {
        int[] pixels = new int[100 * 100];
        Arrays.fill(pixels, 0xFF808080);
        String initial = ObservationImageEncoder.sceneSha256(pixels, 100, 100);
        Arrays.fill(pixels, 0x00878787);
        Arrays.fill(pixels, 0, 100, 0xFFFFFFFF);
        assertEquals(initial, ObservationImageEncoder.sceneSha256(pixels, 100, 100));
        Arrays.fill(pixels, 40 * 100, 60 * 100, 0xFFFF0000);
        assertNotEquals(initial, ObservationImageEncoder.sceneSha256(pixels, 100, 100));
    }

    @Test
    void rejectsInvalidDimensionsBeforeEncodingOrSampling() {
        assertThrows(IllegalArgumentException.class,
                () -> ObservationImageEncoder.encodeJpeg(new int[1], 2, 1, 0, 0.84F));
        assertThrows(IllegalArgumentException.class,
                () -> ObservationImageEncoder.sceneSha256(new int[0], 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> ObservationImageEncoder.sceneSha256(new int[1], Integer.MAX_VALUE, 2));
    }

    @Test
    void encodedBytesCannotBeModifiedByTheCaller() {
        byte[] input = {1, 2, 3};
        var encoded = new ObservationImageEncoder.EncodedImage(input, 1, 1);
        input[0] = 9;
        encoded.bytes()[1] = 9;
        assertEquals(1, encoded.bytes()[0]);
        assertEquals(2, encoded.bytes()[1]);
    }
}
