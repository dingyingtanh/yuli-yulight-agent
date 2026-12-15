package com.yuli.yulight.asset;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

final class AssetImageCodec {

    static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_SIDE = 8_192;
    private static final long MAX_PIXELS = 16_000_000L;

    private AssetImageCodec() {
    }

    static DecodedImage decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("图片大小必须介于 1 字节和 16 MB 之间");
        }
        return decodeStored(bytes);
    }

    static DecodedImage decodeStored(byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw unsupportedImage();
            }
            var reader = readers.next();
            try {
                String contentType = switch (reader.getFormatName().toLowerCase(Locale.ROOT)) {
                    case "png" -> "image/png";
                    case "jpeg", "jpg" -> "image/jpeg";
                    default -> throw unsupportedImage();
                };
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > MAX_SIDE || height > MAX_SIDE
                        || (long) width * height > MAX_PIXELS) {
                    throw new IllegalArgumentException("图片单边不得超过 8192 像素，总面积不得超过 1600 万像素");
                }
                BufferedImage image = reader.read(0);
                if ("image/jpeg".equals(contentType)) {
                    image = JpegOrientation.apply(image, bytes);
                }
                return new DecodedImage(contentType, image);
            } finally {
                reader.dispose();
            }
        } catch (IOException ex) {
            throw new IllegalArgumentException("无法读取图片，文件可能已损坏", ex);
        }
    }

    private static IllegalArgumentException unsupportedImage() {
        return new IllegalArgumentException("仅支持 PNG 或 JPEG 图片");
    }

    record DecodedImage(String contentType, BufferedImage image) {
    }
}
