package cn.isekai.keycloak.avatar.service;

import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarCropParams;
import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import cn.isekai.keycloak.avatar.utils.ImageUtils;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import java.util.Map;

/** Bounded decoding and generation of the fixed avatar variants. */
public final class AvatarImageProcessor {
    private static final int MAX_IMAGE_DIMENSION = 8192;

    private AvatarImageProcessor() {
    }

    /** Reads but does not close the caller's upload stream. */
    public static BufferedImage read(InputStream input, ConfigService config) throws IOException {
        // Keep request I/O outside the decoder exception boundary: genuine read failures are server errors.
        byte[] encoded = input.readNBytes(config.getMaxUploadBytes() + 1);
        if (encoded.length > config.getMaxUploadBytes()) {
            throw new ClientErrorException("Avatar upload exceeds maxUploadBytes", 413);
        }
        try (MemoryCacheImageInputStream imageInput =
                     new MemoryCacheImageInputStream(new ByteArrayInputStream(encoded))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(imageInput);
            if (!readers.hasNext()) {
                throw new BadRequestException("Avatar is not a supported image");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(imageInput, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    throw new BadRequestException("Avatar has invalid dimensions");
                }
                if (width > MAX_IMAGE_DIMENSION || height > MAX_IMAGE_DIMENSION
                        || (long) width * height > config.getMaxImagePixels()) {
                    throw new ClientErrorException("Avatar exceeds the image dimension or pixel limit", 413);
                }
                // Some decoders recover truncated data and only warn; do not persist that partial image.
                boolean[] warned = {false};
                reader.addIIOReadWarningListener((source, warning) -> warned[0] = true);
                BufferedImage image = reader.read(0);
                if (image == null || warned[0]) {
                    throw new BadRequestException("Avatar image is malformed or truncated");
                }
                return image;
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException ex) {
            // The encoded input is already in memory; failures here describe invalid image data, not request I/O.
            throw new BadRequestException("Avatar image is malformed or truncated", ex);
        }
    }

    public static void save(BufferedImage image, AvatarCropParams crop, AvatarStorageProvider storage,
                            AvatarLocation location) throws IOException {
        BufferedImage square = crop == null
                ? ImageUtils.centerCropSquare(image)
                : ImageUtils.cropImage(image, crop.getX(), crop.getY(), crop.getSize());
        PngBuffer encoded = new PngBuffer();
        for (Map.Entry<String, Integer> size : ConfigService.sizeList.entrySet()) {
            BufferedImage resized = ImageUtils.resizeImage(square, size.getValue(), size.getValue());
            encoded.reset();
            if (!ImageIO.write(resized, "PNG", encoded)) {
                throw new IOException("No PNG image writer is available");
            }
            try (InputStream variant = encoded.inputStream()) {
                storage.saveAvatarImage(location, variant, size.getKey());
            }
        }
    }

    /** Reuses the encoding buffer without copying each PNG into a second byte array. */
    private static final class PngBuffer extends ByteArrayOutputStream {
        InputStream inputStream() {
            return new ByteArrayInputStream(buf, 0, count);
        }
    }
}
