package cn.isekai.keycloak.avatar.utils;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ImageUtilsTest {

    private static BufferedImage horizontalGradient(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < width; x++) {
            int rgb = (0xFF << 24) | ((x % 256) << 16);
            for (int y = 0; y < height; y++) {
                image.setRGB(x, y, rgb);
            }
        }
        return image;
    }

    @Test
    void resizeImageProducesRequestedDimensions() {
        BufferedImage source = new BufferedImage(300, 150, BufferedImage.TYPE_INT_ARGB);

        BufferedImage resized = ImageUtils.resizeImage(source, 64, 64);

        assertEquals(64, resized.getWidth());
        assertEquals(64, resized.getHeight());
    }

    @Test
    void centerCropSquareReturnsSquareTakenFromTheMiddle() {
        BufferedImage source = horizontalGradient(200, 100);

        BufferedImage cropped = ImageUtils.centerCropSquare(source);

        assertEquals(100, cropped.getWidth());
        assertEquals(100, cropped.getHeight());
        // width=200, height=100 -> size=100, x offset=(200-100)/2=50, y offset=0
        assertEquals(source.getRGB(50, 0), cropped.getRGB(0, 0));
        assertEquals(source.getRGB(149, 0), cropped.getRGB(99, 0));
    }

    @Test
    void cropImageClampsOutOfBoundsParamsWithoutThrowing() {
        BufferedImage source = new BufferedImage(50, 50, BufferedImage.TYPE_INT_ARGB);

        BufferedImage cropped = assertDoesNotThrow(() -> ImageUtils.cropImage(source, -10, -10, 100000));

        assertEquals(50, cropped.getWidth());
        assertEquals(50, cropped.getHeight());
    }
}
