package cn.isekai.keycloak.avatar.service;

import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarCropParams;
import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import cn.isekai.keycloak.avatar.testutil.MapConfigScope;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import org.junit.jupiter.api.Test;

import javax.imageio.IIOException;
import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AvatarImageProcessorTest {
    private static final AvatarLocation LOCATION = new AvatarLocation("realm-id", "realm", "user", "generation");

    private static ConfigService defaults() {
        return new ConfigService(new MapConfigScope());
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "PNG", bytes));
        return bytes.toByteArray();
    }

    @Test
    void validImageAtExactByteAndPixelLimitsDecodes() throws IOException {
        BufferedImage original = new BufferedImage(12, 9, BufferedImage.TYPE_INT_ARGB);
        original.setRGB(4, 3, Color.GREEN.getRGB());
        byte[] bytes = png(original);
        ConfigService config = new ConfigService(new MapConfigScope()
                .set("maxUploadBytes", Integer.toString(bytes.length))
                .set("maxImagePixels", "108"));

        BufferedImage decoded = AvatarImageProcessor.read(new ByteArrayInputStream(bytes), config);

        assertEquals(12, decoded.getWidth());
        assertEquals(9, decoded.getHeight());
        assertEquals(Color.GREEN.getRGB(), decoded.getRGB(4, 3));
    }

    @Test
    void malformedAndTruncatedImagesAreBadRequests() throws IOException {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < 32; x++) {
            for (int y = 0; y < 32; y++) {
                image.setRGB(x, y, 0xff000000 | (x * 19131 + y * 93117));
            }
        }
        byte[] valid = png(image);
        for (byte[] invalid : new byte[][]{new byte[0], new byte[]{1, 2, 3},
                Arrays.copyOf(valid, 20), Arrays.copyOf(valid, valid.length / 2)}) {
            BadRequestException failure = assertThrows(BadRequestException.class,
                    () -> AvatarImageProcessor.read(new ByteArrayInputStream(invalid), defaults()));
            assertEquals(400, failure.getResponse().getStatus());
        }
    }

    @Test
    void oversizedUploadStopsReadingAtLimitPlusOne() {
        ConfigService config = new ConfigService(new MapConfigScope().set("maxUploadBytes", "64"));
        ByteArrayInputStream input = new ByteArrayInputStream(new byte[200]);

        ClientErrorException failure = assertThrows(ClientErrorException.class,
                () -> AvatarImageProcessor.read(input, config));

        assertEquals(413, failure.getResponse().getStatus());
        assertEquals(135, input.available());
    }

    @Test
    void oversizedPixelCountIsRejectedBeforeTruncatedPixelDataIsDecoded() throws IOException {
        byte[] bytes = png(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB));
        ConfigService config = new ConfigService(new MapConfigScope().set("maxImagePixels", "399"));
        // The complete IHDR is sufficient for dimension preflight, but not for decoding pixel data.
        byte[] headerOnly = Arrays.copyOf(bytes, 33);

        ClientErrorException failure = assertThrows(ClientErrorException.class,
                () -> AvatarImageProcessor.read(new ByteArrayInputStream(headerOnly), config));

        assertEquals(413, failure.getResponse().getStatus());
    }

    @Test
    void imageDimensionLimitAppliesEvenWhenPixelCountIsSmall() throws IOException {
        byte[] bytes = png(new BufferedImage(8193, 1, BufferedImage.TYPE_INT_RGB));
        ClientErrorException failure = assertThrows(ClientErrorException.class,
                () -> AvatarImageProcessor.read(new ByteArrayInputStream(bytes), defaults()));
        assertEquals(413, failure.getResponse().getStatus());
    }

    @Test
    void genuineInputReadFailuresAreNotTranslatedToBadRequests() {
        IOException expected = new IIOException("request connection failed");
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw expected;
            }

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                throw expected;
            }
        };

        IOException failure = assertThrows(IOException.class, () -> AvatarImageProcessor.read(broken, defaults()));
        assertSame(expected, failure);
    }


    @Test
    void saveProducesAllSixPngSizesFromTheExplicitCrop() throws IOException {
        BufferedImage original = coloredBands();
        RecordingStorage storage = new RecordingStorage();

        AvatarImageProcessor.save(original, new AvatarCropParams("0,0,20"), storage, LOCATION);

        assertVariants(storage, Color.RED);
        assertEquals(Color.BLUE.getRGB(), original.getRGB(40, 10));
    }

    @Test
    void missingCropUsesCenteredSquareWithoutStretching() throws IOException {
        RecordingStorage storage = new RecordingStorage();

        AvatarImageProcessor.save(coloredBands(), null, storage, LOCATION);

        assertVariants(storage, Color.GREEN);
    }

    @Test
    void storageFailurePropagatesToTheTransactionOwner() {
        IOException expected = new IOException("disk full");
        RecordingStorage storage = new RecordingStorage() {
            @Override
            public void saveAvatarImage(AvatarLocation location, InputStream input, String size) throws IOException {
                throw expected;
            }
        };
        IOException failure = assertThrows(IOException.class,
                () -> AvatarImageProcessor.save(coloredBands(), null, storage, LOCATION));
        assertSame(expected, failure);
    }

    private static BufferedImage coloredBands() {
        BufferedImage image = new BufferedImage(60, 20, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < 60; x++) {
            int rgb = (x < 20 ? Color.RED : x < 40 ? Color.GREEN : Color.BLUE).getRGB();
            for (int y = 0; y < 20; y++) {
                image.setRGB(x, y, rgb);
            }
        }
        return image;
    }

    private static void assertVariants(RecordingStorage storage, Color expected) throws IOException {
        assertEquals(ConfigService.sizeList.keySet(), storage.images.keySet());
        for (Map.Entry<String, Integer> size : ConfigService.sizeList.entrySet()) {
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(storage.images.get(size.getKey())));
            assertNotNull(decoded);
            assertEquals(size.getValue().intValue(), decoded.getWidth());
            assertEquals(size.getValue().intValue(), decoded.getHeight());
            assertEquals(expected.getRGB(), decoded.getRGB(0, 0));
            assertEquals(expected.getRGB(), decoded.getRGB(decoded.getWidth() / 2, decoded.getHeight() / 2));
            assertEquals(expected.getRGB(), decoded.getRGB(decoded.getWidth() - 1, decoded.getHeight() - 1));
        }
    }

    private static class RecordingStorage implements AvatarStorageProvider {
        final Map<String, byte[]> images = new HashMap<>();

        @Override
        public void saveAvatarImage(AvatarLocation location, InputStream input, String size) throws IOException {
            assertEquals(LOCATION, location);
            assertFalse(images.containsKey(size));
            images.put(size, input.readAllBytes());
        }

        @Override
        public InputStream loadAvatarImage(AvatarLocation location, String size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void removeAvatar(AvatarLocation location) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getAvatarURL(AvatarLocation location, String size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public InputStream loadDefaultAvatar(String realmName, String size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getDefaultAvatarURL(String realmName, String size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void migrateLegacyAvatar(AvatarLocation location) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void removeLegacyAvatar(AvatarLocation location) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void removeOrphans(String realmId, Set<String> activeAvatarIds, Instant olderThan) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() {
        }
    }
}
