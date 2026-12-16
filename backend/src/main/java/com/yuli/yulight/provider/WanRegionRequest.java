package com.yuli.yulight.provider;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** 在内存中校验并组装万相交互式编辑参数，不访问网络。 */
public final class WanRegionRequest {
    /** 此协议和费用提示所对应的固定模型。 */
    public static final String MODEL = "wan2.7-image";
    private static final int MAX_JPEG_BYTES = 20 * 1024 * 1024;

    private WanRegionRequest() { }

    /** 以原图像素宽高同时检查输入、输出限制，避免缩放原图导致选框错位。 */
    public static boolean supportsSize(int width, int height) {
        long area = (long) width * height;
        return width >= 240 && width <= 8000 && height >= 240 && height <= 8000
                && width <= height * 8 && height <= width * 8
                && area >= 768 * 768 && area <= 2048 * 2048;
    }

    // 参数含整张图片和提示词，只交给请求编码器，不写入日志或异常信息。
    static Map<String, Object> build(BufferedImage source, int[] box, String prompt) {
        if (source == null || !supportsSize(source.getWidth(), source.getHeight())) {
            throw new ProviderException("图层原始尺寸不符合万相框选要求", false);
        }
        int width = source.getWidth();
        int height = source.getHeight();
        if (box == null || box.length != 4 || box[0] < 0 || box[1] < 0 || box[2] > width || box[3] > height
                || box[0] >= box[2] || box[1] >= box[3]) {
            throw new ProviderException("选框必须位于原始图层内且有正宽高", false);
        }
        if (prompt == null || prompt.isBlank() || prompt.codePointCount(0, prompt.length()) > 5000) {
            throw new ProviderException("请提供不超过 5000 字的提示词", false);
        }
        var content = List.of(Map.of("image", jpeg(source)), Map.of("text", prompt));
        var message = Map.of("role", "user", "content", content);
        var params = Map.of("bbox_list", List.of(List.of(box.clone())), "size", width + "*" + height,
                "n", 1, "watermark", false, "thinking_mode", false);
        return Map.of("model", MODEL, "input", Map.of("messages", List.of(message)), "parameters", params);
    }

    // 仅复制可见 RGB，剥离原始文件的元数据。即使透明像素位于选框外也要拒绝整图上传。
    private static String jpeg(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        var rgb = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var row = new int[width];
        for (int y = 0; y < height; y++) {
            source.getRGB(0, y, width, 1, row, 0, width);
            for (int pixel : row) {
                if ((pixel >>> 24) != 255) {
                    throw new ProviderException("万相框选不支持含透明像素的图层，请使用本地编辑", false);
                }
            }
            rgb.setRGB(0, y, width, 1, row, 0, width);
        }
        var bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(rgb, "JPEG", output)) {
                throw new ProviderException("当前服务缺少 JPEG 编码器", false);
            }
        } catch (IOException ex) {
            throw new ProviderException("框选原图编码失败", false);
        }
        if (bytes.size() > MAX_JPEG_BYTES) {
            throw new ProviderException("框选原图编码后超过 20 MB", false);
        }
        return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray());
    }
}
