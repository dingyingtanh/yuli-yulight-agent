package com.yuli.yulight.editor;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.web.ApiException;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/** 采纳参数使用原始素材像素坐标。主体继承图层变换，背景按画布尺寸单独生成。 */
record Cutout(UUID layerId, long baseRevision, int width, int height, String backgroundColor, UUID backgroundAssetId) {

    Cutout {
        if (width < 1 || height < 1 || width > 8192 || height > 8192 || (long) width * height > 16_000_000) {
            throw invalidMask();
        }
        if (backgroundColor != null && (backgroundAssetId != null || !backgroundColor.matches("#[0-9a-fA-F]{6}"))) {
            throw invalid("INVALID_BACKGROUND", "背景只能选择一种，纯色请使用 #RRGGBB 格式");
        }
    }

    boolean hasBackground() {
        return backgroundColor != null || backgroundAssetId != null;
    }

    Layer createSubject(AssetService assets, String owner, Layer source, byte[] mask) {
        if (source.locked()) {
            throw invalid("LAYER_LOCKED", "图层已锁定，请先手动解锁");
        }
        if (!source.visible() || source.opacity() == 0) {
            throw invalid("LAYER_NOT_VISIBLE", "请选择可见且不透明度大于零的图层");
        }
        var subject = extract(assets.readPixels(owner, source.assetId()), mask);
        var asset = assets.createProcessed(owner, subject);
        return source.withIdentity(UUID.randomUUID(), "主体").withAsset(asset.id(), source.x(), source.y());
    }

    private BufferedImage extract(BufferedImage source, byte[] mask) {
        if (source.getWidth() != width || source.getHeight() != height || mask.length != width * height) {
            throw invalidMask();
        }
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        boolean nonempty = false;
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            source.getRGB(0, y, width, 1, row, 0, width);
            for (int x = 0; x < width; x++) {
                // 蒙版只衰减素材自带的 alpha，图层不透明度留给画布合成时应用一次。
                int alpha = ((row[x] >>> 24) * Byte.toUnsignedInt(mask[y * width + x]) + 127) / 255;
                row[x] = (alpha << 24) | (row[x] & 0x00ffffff);
                nonempty |= alpha != 0;
            }
            result.setRGB(0, y, width, 1, row, 0, width);
        }
        if (!nonempty) {
            throw invalid("EMPTY_SUBJECT", "主体完全透明，请恢复部分区域后再保存");
        }
        return result;
    }

    Layer createBackground(AssetService assets, String owner, CanvasDocument canvas) {
        int w = canvas.width();
        int h = canvas.height();
        var background = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var graphics = background.createGraphics();
        try {
            if (backgroundColor != null) {
                graphics.setColor(Color.decode(backgroundColor));
                graphics.fillRect(0, 0, w, h);
            } else {
                var image = assets.readPixels(owner, backgroundAssetId);
                double scale = Math.max((double) w / image.getWidth(), (double) h / image.getHeight());
                var transform = AffineTransform.getTranslateInstance(
                        (w - image.getWidth() * scale) / 2, (h - image.getHeight() * scale) / 2);
                transform.scale(scale, scale);
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(image, transform, null);
            }
        } finally {
            graphics.dispose();
        }
        var asset = assets.createProcessed(owner, background);
        return new Layer(UUID.randomUUID(), asset.id(), backgroundColor == null ? "图片背景" : "纯色背景", 0, 0, 0, true);
    }

    static ApiException invalidMask() {
        return invalid("INVALID_MASK", "蒙版尺寸和字节数必须与原素材像素一致");
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
    }
}
