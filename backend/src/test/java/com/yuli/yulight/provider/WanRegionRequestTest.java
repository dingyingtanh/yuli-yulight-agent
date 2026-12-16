package com.yuli.yulight.provider;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WanRegionRequestTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String BEIJING = "https://dashscope.aliyuncs.com";

    @Test
    void constructsOneOpaqueJpegWithASingleBoxInOriginalPixels() throws IOException {
        var image = new BufferedImage(1024, 640, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setColor(java.awt.Color.WHITE);
        graphics.fillRect(0, 0, 1024, 640);
        graphics.dispose();
        var box = new int[]{139, 250, 396, 406};
        var payload = WanRegionRequest.build(image, box, "把图案换成一片叶子");
        box[0] = 0;

        var request = JSON.readTree(JSON.writeValueAsBytes(payload));
        assertThat(request.path("model").asString()).isEqualTo("wan2.7-image");
        assertThat(request.path("parameters")).isEqualTo(JSON.readTree("""
                {"bbox_list":[[[139,250,396,406]]],"size":"1024*640","n":1,"watermark":false,"thinking_mode":false}
                """));
        assertThat(request.at("/input/messages").size()).isEqualTo(1);
        assertThat(request.at("/input/messages/0/role").asString()).isEqualTo("user");
        var content = request.at("/input/messages/0/content");
        assertThat(content.size()).isEqualTo(2);
        assertThat(content.at("/1/text").asString()).isEqualTo("把图案换成一片叶子");
        String encoded = content.at("/0/image").asString();
        String prefix = "data:image/jpeg;base64,";
        assertThat(encoded.startsWith(prefix)).isTrue();
        byte[] jpeg = Base64.getDecoder().decode(encoded.substring(prefix.length()));
        assertThat(jpeg[0] & 255).isEqualTo(255);
        assertThat(jpeg[1] & 255).isEqualTo(216);
        var decoded = ImageIO.read(new ByteArrayInputStream(jpeg));
        assertThat(decoded.getWidth()).isEqualTo(1024);
        assertThat(decoded.getHeight()).isEqualTo(640);
        assertThat(decoded.getColorModel().hasAlpha()).isFalse();
    }

    @Test
    void rejectsEvenOnePartlyTransparentPixelWithoutRevealingThePrompt() {
        var image = new BufferedImage(768, 768, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setColor(java.awt.Color.BLUE);
        graphics.fillRect(0, 0, 768, 768);
        graphics.dispose();
        for (int alpha : new int[]{0, 254}) {
            image.setRGB(767, 767, (alpha << 24) | 0xFF00AA);
            assertThatThrownBy(() -> WanRegionRequest.build(image, new int[]{0, 0, 10, 10}, "未公开的提示词"))
                    .isInstanceOf(ProviderException.class).hasMessageContaining("透明")
                    .hasMessageNotContaining("未公开的提示词");
            assertThat(image.getRGB(767, 767) >>> 24).isEqualTo(alpha);
        }
    }

    @Test
    void enforcesAreaAndAspectRatioWithoutOverflow() {
        assertThat(WanRegionRequest.supportsSize(768, 768)).isTrue();
        assertThat(WanRegionRequest.supportsSize(2048, 2048)).isTrue();
        assertThat(WanRegionRequest.supportsSize(4096, 512)).isTrue();
        assertThat(WanRegionRequest.supportsSize(512, 4096)).isTrue();
        assertThat(WanRegionRequest.supportsSize(4097, 512)).isFalse();
        assertThat(WanRegionRequest.supportsSize(512, 4097)).isFalse();
        assertThat(WanRegionRequest.supportsSize(767, 768)).isFalse();
        assertThat(WanRegionRequest.supportsSize(2049, 2048)).isFalse();
        assertThat(WanRegionRequest.supportsSize(Integer.MAX_VALUE, 768)).isFalse();
        assertThat(WanRegionRequest.supportsSize(-768, -768)).isFalse();
    }

    @Test
    void validatesEveryEdgeAndCountsPromptCodePoints() {
        var image = new BufferedImage(768, 768, BufferedImage.TYPE_INT_RGB);
        for (int[] invalid : new int[][]{null, {}, {1, 2, 3}, {-1, 0, 1, 1}, {0, 0, 769, 768},
                {0, 2, 10, 2}, {1, 10, 1, 50}, {0, 0, 768, 769}, {0, -1, 2, 1}}) {
            assertThatThrownBy(() -> WanRegionRequest.build(image, invalid, "消除"))
                    .isInstanceOf(ProviderException.class).hasMessageContaining("选框");
        }
        var box = new int[]{767, 767, 768, 768};
        String limit = "🌿".repeat(5000);
        var data = JSON.readTree(JSON.writeValueAsBytes(WanRegionRequest.build(image, box, limit)));
        assertThat(data.at("/input/messages/0/content/1/text").asString()).isEqualTo(limit);
        for (String invalid : new String[]{null, "", " \n", limit + "花"}) {
            assertThatThrownBy(() -> WanRegionRequest.build(image, box, invalid))
                    .isInstanceOf(ProviderException.class).hasMessageContaining("提示词");
        }
    }

    @Test
    void onlyBeijingAndTheApprovedModelCanUseInteractiveEditing() {
        assertThat(provider(BEIJING, "wan2.7-image").supportsRegion()).isTrue();
        assertThat(provider("https://work-123.cn-beijing.maas.aliyuncs.com/", "wan2.7-image").supportsRegion()).isTrue();
        assertThat(provider("https://dashscope-intl.aliyuncs.com", "wan2.7-image").supportsRegion()).isFalse();
        assertThat(provider("https://work-123.cn-hongkong.maas.aliyuncs.com", "wan2.7-image").supportsRegion()).isFalse();
        assertThat(provider(BEIJING, "wan2.7-image-pro").supportsRegion()).isFalse();
        assertThatThrownBy(() -> provider(BEIJING + ".invalid", "wan2.7-image")).isInstanceOf(ProviderException.class);
        assertThatThrownBy(() -> provider(BEIJING + "/generation", "wan2.7-image")).isInstanceOf(ProviderException.class);
        var mock = new MockImageProvider();
        assertThat(mock.supportsRegion()).isFalse();
        assertThatThrownBy(() -> mock.submitRegion(null, null, null)).isInstanceOf(ProviderException.class);
    }

    private static ImageProvider provider(String baseUrl, String model) {
        return new DashScopeImageProvider(JSON, "offline-test-key", baseUrl, model);
    }
}
