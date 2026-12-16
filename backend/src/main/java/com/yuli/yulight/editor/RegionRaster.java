package com.yuli.yulight.editor;

import com.yuli.yulight.web.ApiException;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import org.springframework.http.HttpStatus;

/** 在原素材的像素网格上保留精确选区。原图和候选图均只读，编辑返回独立的无损合成结果。 */
final class RegionRaster {

    private final BufferedImage source;
    private final RegionSelection rect;
    private final Projection projection;
    private final int[] left, right, top, bottom;
    private final int[] box;
    private final int selectedPixels;

    static RegionRaster select(CanvasDocument canvas, Layer layer, BufferedImage source, RegionSelection rect) {
        if (rect == null) throw invalid("INVALID_SELECTION", "请先在画布内框选区域");
        rect.requireInside(canvas);
        return new RegionRaster(layer, source, rect);
    }

    private RegionRaster(Layer layer, BufferedImage source, RegionSelection rect) {
        this.source = source;
        this.rect = rect;
        int width = source.getWidth(), height = source.getHeight();
        left = new int[height];
        right = new int[height];
        top = new int[width];
        bottom = new int[width];
        box = new int[]{width, height, 0, 0};

        projection = Projection.of(layer);

        // 仿射变换下矩形保持凸性，每行、每列命中的像素均为连续区间。只需保存各区间两端。
        int count = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double sx = projection.canvasX(x, y);
                double sy = projection.canvasY(x, y);
                if (sx < rect.x() || sx >= rect.x() + rect.width()
                        || sy < rect.y() || sy >= rect.y() + rect.height()) continue;
                if (right[y] == 0) left[y] = x;
                if (bottom[x] == 0) top[x] = y;
                right[y] = x + 1;
                bottom[x] = y + 1;
                count++;
            }
            if (right[y] != 0) {
                box[0] = Math.min(box[0], left[y]);
                box[1] = Math.min(box[1], y);
                box[2] = Math.max(box[2], right[y]);
                box[3] = y + 1;
            }
        }
        if (count == 0) throw invalid("EMPTY_SELECTION", "选框未覆盖所选图层的像素中心，请调整选框");
        selectedPixels = count;
    }

    // 与画布相同，先缩放、再旋转、最后平移。直角时把三角函数残差归零，避免误判边界中心。
    private record Projection(double a, double b, double c, double d, double tx, double ty) {
        static Projection of(Layer layer) {
            double degrees = layer.rotation() % 360;
            double radians = degrees * Math.PI / 180;
            double cos = Math.abs(degrees % 180) == 90 ? 0 : Math.cos(radians);
            double sin = degrees % 180 == 0 ? 0 : Math.sin(radians);
            double a = layer.scaleX() * cos, b = layer.scaleX() * sin;
            double c = -layer.scaleY() * sin, d = layer.scaleY() * cos;
            double determinant = a * d - b * c;
            if (!Double.isFinite(layer.x()) || !Double.isFinite(layer.y()) || !Double.isFinite(determinant)
                    || layer.scaleX() <= 0 || layer.scaleY() <= 0 || determinant <= 0) {
                throw invalid("INVALID_LAYER_TRANSFORM", "所选图层的变换参数无效");
            }
            return new Projection(a, b, c, d, layer.x(), layer.y());
        }

        double canvasX(int x, int y) { return tx + a * (x + .5) + c * (y + .5); }
        double canvasY(int x, int y) { return ty + b * (x + .5) + d * (y + .5); }
    }

    /** 外接框按原素材的左、上、右、下返回，仅用于标注，合成使用精确选区。 */
    int[] box() {
        return box.clone();
    }

    int selectedPixels() {
        return selectedPixels;
    }

    BufferedImage composite(BufferedImage candidate) {
        requireSameSize(candidate);
        return edit((row, y, start, end) -> candidate.getRGB(start, y, end - start, 1, row, start, source.getWidth()));
    }

    private interface Fill {
        void apply(int[] row, int y, int start, int end);
    }

    private BufferedImage edit(Fill fill) {
        int width = source.getWidth();
        var result = new BufferedImage(width, source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        int[] row = new int[width];
        for (int y = 0; y < source.getHeight(); y++) {
            source.getRGB(0, y, width, 1, row, 0, width);
            if (right[y] > 0) fill.apply(row, y, left[y], right[y]);
            result.setRGB(0, y, width, 1, row, 0, width);
        }
        return result;
    }

    /** 在画布上将替换图等比铺满选框，按选区所用的同一个像素中心采样，避免旋转时漏掉边界。 */
    BufferedImage replace(BufferedImage replacement) {
        int width = replacement.getWidth(), height = replacement.getHeight();
        double scale = Math.max((double) rect.width() / width, (double) rect.height() / height);
        double originX = rect.x() + (rect.width() - width * scale) / 2;
        double originY = rect.y() + (rect.height() - height * scale) / 2;
        var blend = new Blend();
        return edit((row, y, start, end) -> {
            for (int x = start; x < end; x++) {
                double u = Math.clamp((projection.canvasX(x, y) - originX) / scale - .5, 0, width - 1);
                double v = Math.clamp((projection.canvasY(x, y) - originY) / scale - .5, 0, height - 1);
                row[x] = blend.sample(replacement, u, v);
            }
        });
    }

    /** 取同行同列最近的框外像素按距离倒数插值，适合纯色或渐变背景。 */
    BufferedImage erase() {
        int width = source.getWidth(), height = source.getHeight();
        if (selectedPixels == width * height) throw invalid("NO_ERASE_BACKGROUND", "请缩小选框，保留可供填充的背景");
        int[] above = new int[width], below = new int[width];
        var boundary = new Blend();
        for (int x = 0; x < width; x++) {
            if (bottom[x] == 0) continue;
            if (top[x] > 0) {
                above[x] = source.getRGB(x, top[x] - 1);
                boundary.add(above[x], 1);
            }
            if (bottom[x] < height) {
                below[x] = source.getRGB(x, bottom[x]);
                boundary.add(below[x], 1);
            }
        }
        // 旋转后选区的中部可能同时覆盖整行与整列，取所有可用边缘的均值兜底。
        for (int y = 0; y < height; y++) {
            if (right[y] == 0) continue;
            if (left[y] > 0) boundary.add(source.getRGB(left[y] - 1, y), 1);
            if (right[y] < width) boundary.add(source.getRGB(right[y], y), 1);
        }
        int fallback = boundary.argb();
        var blend = new Blend();
        return edit((row, y, start, end) -> {
            for (int x = start; x < end; x++) {
                blend.clear();
                if (start > 0) blend.add(row[start - 1], 1.0 / (x - start + 1));
                if (end < width) blend.add(row[end], 1.0 / (end - x));
                if (top[x] > 0) blend.add(above[x], 1.0 / (y - top[x] + 1));
                if (bottom[x] < height) blend.add(below[x], 1.0 / (bottom[x] - y));
                row[x] = blend.weight > 0 ? blend.argb() : fallback;
            }
        });
    }

    // 按预乘透明度混色，透明背景携带的隐藏 RGB 不应染到可见像素。
    private static final class Blend {
        private double weight, alpha, red, green, blue;

        void clear() {
            weight = alpha = red = green = blue = 0;
        }

        void add(int pixel, double w) {
            double aw = w * (pixel >>> 24);
            weight += w;
            alpha += aw;
            red += aw * ((pixel >>> 16) & 255);
            green += aw * ((pixel >>> 8) & 255);
            blue += aw * (pixel & 255);
        }

        int argb() {
            if (alpha == 0) return 0;
            return (int) Math.round(alpha / weight) << 24 | (int) Math.round(red / alpha) << 16
                    | (int) Math.round(green / alpha) << 8 | (int) Math.round(blue / alpha);
        }

        int sample(BufferedImage image, double u, double v) {
            int x = (int) u, y = (int) v;
            double dx = u - x, dy = v - y;
            int pixel = image.getRGB(x, y);
            if (dx == 0 && dy == 0) return pixel;
            clear();
            add(pixel, (1 - dx) * (1 - dy));
            if (dx > 0) add(image.getRGB(x + 1, y), dx * (1 - dy));
            if (dy > 0) add(image.getRGB(x, y + 1), (1 - dx) * dy);
            if (dx > 0 && dy > 0) add(image.getRGB(x + 1, y + 1), dx * dy);
            return argb();
        }
    }

    /** 对编码后回读的结果逐行核对选区外所有 ARGB 通道，包括透明像素的 RGB。 */
    void verify(BufferedImage result) {
        requireSameSize(result);
        int width = source.getWidth();
        int[] original = new int[width], saved = new int[width];
        for (int y = 0; y < source.getHeight(); y++) {
            source.getRGB(0, y, width, 1, original, 0, width);
            result.getRGB(0, y, width, 1, saved, 0, width);
            if (!Arrays.equals(original, 0, left[y], saved, 0, left[y])
                    || !Arrays.equals(original, right[y], width, saved, right[y], width)) {
                throw invalid("OUTSIDE_SELECTION_CHANGED", "候选图改变了选框外的像素，无法采纳");
            }
        }
    }

    private void requireSameSize(BufferedImage image) {
        if (image == null || image.getWidth() != source.getWidth() || image.getHeight() != source.getHeight()) {
            throw invalid("CANDIDATE_SIZE_MISMATCH", "候选图尺寸与原素材不一致，无法合成");
        }
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
    }
}
