package com.yuli.yulight.provider;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MockImageProviderTest {

    @Test
    void generatesDeterministicAndDistinctPngCandidates() throws Exception {
        MockImageProvider provider = new MockImageProvider();

        GenerationResult result = provider.submit("海边的落日", 2);

        assertThat(result.ticket()).isNull();
        assertThat(result.images()).hasSize(2);
        byte[] first = result.images().getFirst();
        assertThat(first).isEqualTo(provider.submit("海边的落日", 2).images().getFirst());
        assertThat(first).isNotEqualTo(result.images().getLast());
        var decoded = ImageIO.read(new ByteArrayInputStream(first));
        assertThat(decoded.getWidth()).isEqualTo(768);
        assertThat(decoded.getHeight()).isEqualTo(768);
    }

    @Test
    void rejectsCandidateCountOutsideTheSupportedRange() {
        assertThatThrownBy(() -> new MockImageProvider().submit("图像", 5))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
