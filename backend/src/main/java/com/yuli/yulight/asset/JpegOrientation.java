package com.yuli.yulight.asset;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class JpegOrientation {

    private JpegOrientation() {
    }

    static BufferedImage apply(BufferedImage source, byte[] jpeg) {
        int orientation = read(jpeg);
        if (orientation < 2 || orientation > 8) {
            return source;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        boolean transposed = orientation >= 5;
        var image = new BufferedImage(transposed ? height : width, transposed ? width : height,
                BufferedImage.TYPE_INT_RGB);
        AffineTransform transform = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, width, height);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, height);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, height, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, height, width);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, width);
            default -> throw new IllegalStateException("无效的 JPEG 方向");
        };
        var graphics = image.createGraphics();
        try {
            graphics.drawImage(source, transform, null);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    private static int read(byte[] jpeg) {
        int cursor = 2;
        while (cursor + 3 < jpeg.length && unsigned(jpeg[cursor++]) == 0xff) {
            while (cursor < jpeg.length && unsigned(jpeg[cursor]) == 0xff) {
                cursor++;
            }
            if (cursor + 2 >= jpeg.length) {
                break;
            }
            int marker = unsigned(jpeg[cursor++]);
            if (marker == 0xda || marker == 0xd9) {
                break;
            }
            if (marker == 1 || marker >= 0xd0 && marker <= 0xd7) {
                continue;
            }
            int length = (unsigned(jpeg[cursor]) << 8) | unsigned(jpeg[cursor + 1]);
            if (length < 2 || cursor + length > jpeg.length) {
                break;
            }
            if (marker == 0xe1) {
                int orientation = readExif(jpeg, cursor + 2, cursor + length);
                if (orientation > 0) {
                    return orientation;
                }
            }
            cursor += length;
        }
        return 1;
    }

    private static int readExif(byte[] jpeg, int start, int end) {
        if (end - start < 14 || jpeg[start] != 'E' || jpeg[start + 1] != 'x' || jpeg[start + 2] != 'i'
                || jpeg[start + 3] != 'f' || jpeg[start + 4] != 0 || jpeg[start + 5] != 0) {
            return 0;
        }
        int tiffStart = start + 6;
        var buffer = ByteBuffer.wrap(jpeg, tiffStart, end - tiffStart).slice();
        int byteOrder = buffer.getShort(0);
        if (byteOrder == 0x4949) {
            buffer.order(ByteOrder.LITTLE_ENDIAN);
        } else if (byteOrder != 0x4d4d) {
            return 0;
        }
        int index = buffer.getInt(4);
        if (buffer.getShort(2) != 42 || index < 8 || index > buffer.capacity() - 2) {
            return 0;
        }
        int entries = Short.toUnsignedInt(buffer.getShort(index));
        int entryOffset = index + 2;
        for (int entry = 0; entry < entries && entryOffset <= buffer.capacity() - 12; entry++, entryOffset += 12) {
            if (buffer.getShort(entryOffset) == 0x112 && buffer.getShort(entryOffset + 2) == 3
                    && buffer.getInt(entryOffset + 4) == 1) {
                return Short.toUnsignedInt(buffer.getShort(entryOffset + 8));
            }
        }
        return 0;
    }

    private static int unsigned(byte value) {
        return Byte.toUnsignedInt(value);
    }
}
