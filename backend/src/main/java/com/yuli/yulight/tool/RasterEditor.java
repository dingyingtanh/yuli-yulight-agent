package com.yuli.yulight.tool;

import java.awt.image.BufferedImage;

final class RasterEditor {

    private RasterEditor() {
    }

    static BufferedImage crop(BufferedImage source, int x, int y, int width, int height) {
        if (x < 0 || y < 0 || width < 1 || height < 1
                || (long) x + width > source.getWidth() || (long) y + height > source.getHeight()) {
            throw new IllegalArgumentException("裁剪范围超出了图层边界");
        }
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] pixels = new int[width];
        for (int row = 0; row < height; row++) {
            source.getRGB(x, y + row, width, 1, pixels, 0, width);
            result.setRGB(0, row, width, 1, pixels, 0, width);
        }
        return result;
    }

    static BufferedImage adjust(BufferedImage source, double brightness, double saturation) {
        int width = source.getWidth();
        int height = source.getHeight();
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        double valueOffset = brightness * 255 / 100;
        double chroma = 1 + saturation / 100;
        int[] pixels = new int[width];
        for (int row = 0; row < height; row++) {
            source.getRGB(0, row, width, 1, pixels, 0, width);
            for (int column = 0; column < width; column++) {
                pixels[column] = adjustedPixel(pixels[column], valueOffset, chroma);
            }
            result.setRGB(0, row, width, 1, pixels, 0, width);
        }
        return result;
    }

    private static int adjustedPixel(int pixel, double valueOffset, double chroma) {
        int red = (pixel >>> 16) & 0xff;
        int green = (pixel >>> 8) & 0xff;
        int blue = pixel & 0xff;
        double luma = 0.2126 * red + 0.7152 * green + 0.0722 * blue;
        return (pixel & 0xff000000)
                | (channel(luma + (red - luma) * chroma + valueOffset) << 16)
                | (channel(luma + (green - luma) * chroma + valueOffset) << 8)
                | channel(luma + (blue - luma) * chroma + valueOffset);
    }

    private static int channel(double value) {
        return (int) Math.round(Math.clamp(value, 0, 255));
    }
}
